#!/usr/bin/env bash
# Provisions a HellFire server. Runs ON the server as root, from a cloned repo whose private env files already exist:
#   sudo bash tools/provision-remote.sh --repo-dir DIR --domain D [--email E] [--run-as USER] [--install-packages]
#        [--skip-cert] [--only STEP[,STEP]] [--dry-run]
#   bash tools/provision-remote.sh --print-env-keys
# Steps (in this order, each idempotent): packages node postgres deps units nginx cert health.
# Every step prints exactly one machine-readable line:  HF-STEP <name> <ok|skip|fail> <short message>
# Exit 0 when every step is ok or skip; the first fail stops the run with a non-zero exit. Env file contents are never printed.
set -euo pipefail

STEPS=(packages node postgres deps units nginx cert health)
NODE_MAJOR=24                      # used only when no installed Node meets the repo's engines minimum
NODE_ROOT_DIR=/opt/hellfire/node   # official nodejs.org tarballs are unpacked here; "current" links to the active one
WEBROOT=/var/www/certbot
usage_text="Usage: provision-remote.sh --repo-dir DIR --domain D [--email E] [--run-as USER] [--install-packages] [--skip-cert] [--only STEP[,STEP]] [--dry-run] | --print-env-keys"

# <file> <KEY> <required|optional> <description>   (derived from server/app/main.py, web/api/src/config.ts, the workers and the units)
env_keys() {
    cat <<'EOF'
web/.env DATABASE_URL required Local PostgreSQL URL over the Unix socket, e.g. postgresql:///hellfire?host=/run/postgresql (no password; the role must equal the service user)
web/.env SYNC_TOKEN required Bearer token the phone uses for web sync (at least 32 random characters)
web/.env SESSION_SECRET required Website session signing secret (at least 32 random characters)
web/.env OWNER_PASSWORD_HASH required Website password hash starting with scrypt: (cd web/api && npm run hash-password, password on stdin)
web/.env PORT optional API listen port (default 3911)
web/.env HOST optional API listen address (default 127.0.0.1)
web/.env LIBRARY_QUOTA_BYTES optional Library upload quota in bytes (default 8 GiB)
server/.env DEVICE_TOKEN required Relay bearer token shared with the phone (at least 32 characters)
server/.env STORE_KEY_BASE64 required Base64 of a 32-byte key encrypting the relay spool (same value as the matching worker)
server/.env GUARD_PAYLOAD_KEY_BASE64 optional Base64 key for theft-guard payloads (empty disables)
server/.env GUARD_TIMEOUT_SECONDS optional Theft-guard heartbeat timeout, minimum 120 (default 180)
server/.env GUARD_SMTP_HOST optional Theft-guard alert mail SMTP host
server/.env GUARD_SMTP_PORT optional Theft-guard alert mail SMTP port (default 465)
server/.env GUARD_SMTP_USER optional Theft-guard alert mail SMTP user
server/.env GUARD_SMTP_PASSWORD optional Theft-guard alert mail SMTP password
server/.env GUARD_MAIL_FROM optional Theft-guard alert mail sender address
server/.env GUARD_MAIL_TO optional Theft-guard alert mail recipient address
server/.env META_APP_SECRET optional Official Meta WhatsApp transport only: app secret
server/.env META_ACCESS_TOKEN optional Official Meta WhatsApp transport only: Graph access token
server/.env META_PHONE_NUMBER_ID optional Official Meta WhatsApp transport only: phone number id
server/.env META_WABA_ID optional Official Meta WhatsApp transport only: business account id
server/.env WEBHOOK_VERIFY_TOKEN optional Official Meta WhatsApp transport only: webhook verify token
server/.env GRAPH_API_VERSION optional Official Meta WhatsApp transport only: Graph API version such as v21.0
server/.env.relay-whatsapp DEVICE_TOKEN optional Overrides DEVICE_TOKEN for the WhatsApp relay only (own token per relay)
server/.env.relay-whatsapp STORE_KEY_BASE64 optional Overrides STORE_KEY_BASE64 for the WhatsApp relay only (must equal the WhatsApp worker's key)
server/.env.relay-telegram DEVICE_TOKEN optional Overrides DEVICE_TOKEN for the Telegram relay only (own token per relay)
server/.env.relay-telegram STORE_KEY_BASE64 optional Overrides STORE_KEY_BASE64 for the Telegram relay only (must equal the Telegram worker's key)
server/.env.worker-whatsapp STORE_KEY_BASE64 required Same key as the WhatsApp relay; the worker file holds nothing else secret
server/.env.worker-whatsapp CHROME_BIN optional Path of an installed Chrome/Chromium instead of Puppeteer's download
server/.env.worker-telegram STORE_KEY_BASE64 required Same key as the Telegram relay
server/.env.worker-telegram TELEGRAM_API_ID required The owner's api_id from https://my.telegram.org
server/.env.worker-telegram TELEGRAM_API_HASH required The owner's api_hash from https://my.telegram.org
server/.env.worker-telegram TELEGRAM_PASSWORD optional Telegram two-step verification password, only if the account has one
EOF
}

repo= domain= email= run_as= install_packages=0 skip_cert=0 only= dry_run=0 print_keys=0 render_to= node_bin_arg=
die_usage() { echo "$1" >&2; echo "$usage_text" >&2; exit 2; }
while (($#)); do
    case "$1" in
        --repo-dir) (($# > 1)) || die_usage "--repo-dir needs a value"; repo=$2; shift 2 ;;
        --domain) (($# > 1)) || die_usage "--domain needs a value"; domain=$2; shift 2 ;;
        --email) (($# > 1)) || die_usage "--email needs a value"; email=$2; shift 2 ;;
        --run-as) (($# > 1)) || die_usage "--run-as needs a value"; run_as=$2; shift 2 ;;
        --only) (($# > 1)) || die_usage "--only needs a value"; only=$2; shift 2 ;;
        --install-packages) install_packages=1; shift ;;
        --skip-cert) skip_cert=1; shift ;;
        --dry-run) dry_run=1; shift ;;
        --print-env-keys) print_keys=1; shift ;;
        --render-to) (($# > 1)) || die_usage "--render-to needs a value"; render_to=$2; shift 2 ;;   # test hook: write rendered units and sites there, change nothing else
        --node-bin) (($# > 1)) || die_usage "--node-bin needs a value"; node_bin_arg=$2; shift 2 ;;  # with --render-to only
        -h|--help) echo "$usage_text"; exit 0 ;;
        *) die_usage "Unknown argument: $1" ;;
    esac
done
if ((print_keys)); then env_keys; exit 0; fi

[[ -n "$repo" && -n "$domain" ]] || die_usage "--repo-dir and --domain are required"
[[ "$repo" =~ ^/[A-Za-z0-9._/-]+$ && "$repo" != *..* ]] || die_usage "--repo-dir must be an absolute path of letters, digits, . _ / - without .."
[[ "$domain" =~ ^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$ ]] || die_usage "--domain must be a lowercase host name such as hellfire.mydomain.com"
[[ -z "$email" || "$email" =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+$ ]] || die_usage "Unsupported --email"
[[ -z "$run_as" || "$run_as" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || die_usage "Unsupported --run-as user name"
repo=${repo%/}
selected=("${STEPS[@]}")
if [[ -n "$only" ]]; then
    IFS=, read -r -a requested <<<"$only"
    for s in "${requested[@]}"; do
        [[ " ${STEPS[*]} " == *" $s "* ]] || die_usage "Unknown step '$s' (steps: ${STEPS[*]})"
    done
    selected=("${requested[@]}")
fi
is_selected() { [[ " ${selected[*]} " == *" $1 "* ]]; }

# ---- reporting ---------------------------------------------------------------------------------------------------
current_step= reported=0
cleanup_paths=()
report() { # report STEP STATUS MESSAGE
    local msg=${3//$'\n'/ }
    echo "HF-STEP $1 $2 $msg"
    reported=1
}
fail() { report "$current_step" fail "$1"; exit 1; }
on_exit() {
    local code=$?
    ((${#cleanup_paths[@]})) && rm -rf "${cleanup_paths[@]}"
    if ((code != 0 && !reported)) && [[ -n "$current_step" ]]; then report "$current_step" fail "unexpected error, see the log lines above"; fi
}
trap on_exit EXIT
log() { echo "# $*"; }

# ---- dry run -----------------------------------------------------------------------------------------------------
plan() { # plan STEP: the commands the step would run
    case $1 in
        packages) echo "+ <apt-get|dnf|pacman> install nginx certbot git curl python3-venv postgresql build tools xz openssl" ;;
        node) echo "+ keep a Node >= the engines minimum, else download nodejs.org/dist/latest-v$NODE_MAJOR.x linux tarball, verify SHASUMS256.txt, unpack under $NODE_ROOT_DIR" ;;
        postgres) echo "+ systemctl enable --now postgresql; psql: CREATE ROLE/DATABASE named by DATABASE_URL in $repo/web/.env if missing" ;;
        deps) echo "+ python3 -m venv $repo/server/.venv && pip install -r server/requirements.txt"
            echo "+ npm ci (server/whatsapp-web, server/telegram, web/api, web/frontend) as ${run_as:-<repo owner>}; npm run build (web/api, web/frontend)" ;;
        units) echo "+ render server/systemd/*.service web/systemd/*.service with repo $repo and the node binary into /etc/systemd/system"
            echo "+ systemctl daemon-reload; enable and restart hellfire-web-api hellfire-web-frontend hellfire-relay hellfire-relay-telegram (+ workers whose env file exists)" ;;
        nginx) echo "+ render web/nginx/hellfire.public.conf.template for $domain (HTTP only until a certificate exists) into /etc/nginx; nginx -t; reload" ;;
        cert) echo "+ certbot certonly --webroot -w $WEBROOT -d $domain --non-interactive --agree-tos --keep-until-expiring"
            echo "+ install renewal hook reloading nginx; enable certbot timer; re-render nginx with TLS" ;;
        health) echo "+ systemctl is-active for the units and nginx; nginx -t; curl --resolve $domain:443:127.0.0.1 /login and a relay route; /whatsapp/health must be 404" ;;
    esac
}
if ((dry_run)); then
    for s in "${STEPS[@]}"; do
        current_step=$s
        if ! is_selected "$s"; then report "$s" skip "not selected"; continue; fi
        plan "$s"
        report "$s" skip "dry run"
    done
    exit 0
fi

[[ -n "$render_to" || $EUID -eq 0 ]] || die_usage "Run as root (sudo bash tools/provision-remote.sh ...)."
[[ -d "$repo/server" && -d "$repo/web" ]] || { echo "Repo checkout not found at $repo" >&2; exit 2; }
[[ -n "$run_as" ]] || run_as=$(stat -c %U "$repo")
id -u "$run_as" >/dev/null 2>&1 || { echo "User $run_as does not exist" >&2; exit 2; }
[[ "$run_as" != root ]] || { echo "Services must not run as root: pass --run-as with the SSH user that owns the repo" >&2; exit 2; }
run_home=$(getent passwd "$run_as" | cut -d: -f6)
template="$repo/web/nginx/hellfire.public.conf.template"
node_bin= node_dir= node_root=

# ---- helpers -----------------------------------------------------------------------------------------------------
secure_env_file() { chown "$run_as:" "$1" && chmod 600 "$1"; }

require_env() { # require_env relative-path ... (fails the step when missing; fixes owner and mode)
    local f
    for f in "$@"; do
        [[ -f "$repo/$f" ]] || fail "$f is missing; the phone must write it before provisioning"
        secure_env_file "$repo/$f"
    done
}

as_user() { # as_user DIR COMMAND...  (runs as the service user with the chosen Node first on PATH)
    local dir=$1; shift
    runuser -u "$run_as" -- env "HOME=$run_home" "PATH=${node_dir:+$node_dir:}/usr/local/bin:/usr/bin:/bin" \
        bash -c 'cd "$1" && shift && exec "$@"' _ "$dir" "$@"
}

version_ge() { [[ $(printf '%s\n%s\n' "$1" "$2" | sort -V | head -1) == "$2" ]]; }

node_minimum() {
    cat "$repo"/server/whatsapp-web/package.json "$repo"/server/telegram/package.json "$repo"/web/api/package.json "$repo"/web/frontend/package.json |
        grep -oE '"node": *">=[0-9]+(\.[0-9]+)*"' | grep -oE '[0-9]+(\.[0-9]+)*' | sort -V | tail -1
}

node_ok() { # node_ok BIN MIN: BIN runs, is new enough and has npm beside it
    local v
    [[ -x "$1" && -x "$(dirname "$1")/npm" ]] || return 1
    v=$("$1" -p 'process.versions.node' 2>/dev/null) || return 1
    version_ge "$v" "$2"
}

locate_node() { # sets node_bin, node_dir, node_root; returns 1 when no suitable Node exists
    local min candidate
    min=$(node_minimum)
    for candidate in "$NODE_ROOT_DIR/current/bin/node" "$(command -v node || true)"; do
        [[ -n "$candidate" ]] || continue
        if node_ok "$candidate" "$min"; then
            node_bin=$candidate
            node_dir=$(dirname "$candidate")
            node_root=$(dirname "$node_dir")
            return 0
        fi
    done
    return 1
}

need_node() { locate_node || fail "no Node.js >= $(node_minimum) found; run the node step first"; }

pm=
detect_pm() {
    local c
    for c in apt-get dnf pacman; do command -v "$c" >/dev/null 2>&1 && { pm=$c; return 0; }; done
    return 1
}

# ---- steps -------------------------------------------------------------------------------------------------------
step_packages() {
    detect_pm || fail "no supported package manager (apt, dnf or pacman)"
    case $pm in
        apt-get)
            export DEBIAN_FRONTEND=noninteractive
            apt-get update
            apt-get install -y nginx certbot git curl ca-certificates openssl xz-utils tar util-linux python3 python3-venv python3-pip postgresql build-essential ;;
        dnf)
            dnf install -y nginx certbot git curl ca-certificates openssl xz tar util-linux python3 python3-pip postgresql-server gcc gcc-c++ make ;;
        pacman)
            pacman -S --needed --noconfirm nginx certbot git curl ca-certificates openssl xz tar util-linux python python-pip postgresql base-devel ;;
    esac
    report packages ok "installed with $pm"
}

step_node() {
    local min arch base sums line name hash tmp dir
    min=$(node_minimum)
    [[ -n "$min" ]] || fail "could not read the Node engines minimum from the package.json files"
    if locate_node; then
        report node skip "Node $("$node_bin" -p 'process.versions.node') at $node_bin already satisfies >= $min"
        return
    fi
    command -v curl >/dev/null && command -v sha256sum >/dev/null && command -v tar >/dev/null || fail "curl, sha256sum and tar are required"
    case $(uname -m) in
        x86_64) arch=x64 ;;
        aarch64|arm64) arch=arm64 ;;
        armv7l) arch=armv7l ;;
        *) fail "unsupported CPU architecture $(uname -m) for the official Node.js tarball" ;;
    esac
    base="https://nodejs.org/dist/latest-v$NODE_MAJOR.x"
    log "Downloading the Node.js $NODE_MAJOR.x checksum list from $base"
    sums=$(curl -fsSL --proto '=https' --tlsv1.2 --max-time 60 "$base/SHASUMS256.txt") || fail "could not download SHASUMS256.txt from nodejs.org"
    line=$(grep -E "  node-v[0-9]+\.[0-9]+\.[0-9]+-linux-$arch\.tar\.xz\$" <<<"$sums" | head -1 || true)
    [[ -n "$line" ]] || fail "no linux-$arch tarball listed in SHASUMS256.txt"
    hash=${line%% *}
    name=${line##* }
    [[ "$hash" =~ ^[0-9a-f]{64}$ && "$name" =~ ^node-v[0-9]+\.[0-9]+\.[0-9]+-linux-[a-z0-9]+\.tar\.xz$ ]] || fail "unexpected SHASUMS256.txt entry"
    dir="$NODE_ROOT_DIR/${name%.tar.xz}"
    if [[ ! -x "$dir/bin/node" ]]; then
        tmp=$(mktemp -d)
        cleanup_paths+=("$tmp")
        log "Downloading $name"
        curl -fSL --proto '=https' --tlsv1.2 --max-time 600 -o "$tmp/$name" "$base/$name" || fail "download of $name failed"
        (cd "$tmp" && echo "$hash  $name" | sha256sum -c --status -) || fail "checksum of $name does not match SHASUMS256.txt"
        mkdir -p "$NODE_ROOT_DIR"
        tar -xJf "$tmp/$name" -C "$NODE_ROOT_DIR" || fail "could not unpack $name (is xz installed?)"
    fi
    ln -sfn "$dir" "$NODE_ROOT_DIR/current"
    locate_node || fail "the unpacked Node.js does not satisfy >= $min"
    report node ok "installed $("$node_bin" -p 'process.versions.node') at $NODE_ROOT_DIR/current"
}

postgres_cluster_ready() {
    if command -v postgresql-setup >/dev/null 2>&1 && [[ ! -f /var/lib/pgsql/data/PG_VERSION ]]; then
        log "Initialising the PostgreSQL cluster"
        postgresql-setup --initdb
    elif [[ -d /var/lib/postgres && ! -f /var/lib/postgres/data/PG_VERSION ]]; then
        log "Initialising the PostgreSQL cluster"
        (cd / && runuser -u postgres -- initdb --locale=C.UTF-8 -E UTF8 -D /var/lib/postgres/data)
    fi
}

step_postgres() {
    local url parsed role db i
    require_env web/.env
    command -v psql >/dev/null 2>&1 || fail "PostgreSQL is not installed (run with --install-packages)"
    url=$(grep -E '^DATABASE_URL=' "$repo/web/.env" | tail -1 | cut -d= -f2- || true)
    [[ -n "$url" ]] || fail "web/.env has no DATABASE_URL"
    parsed=$(printf '%s\n' "$url" | python3 -I -c '
import sys, urllib.parse as u
raw = sys.stdin.readline().strip().strip("\"\x27")
p = u.urlsplit(raw)
if p.scheme not in ("postgresql", "postgres"):
    sys.exit("DATABASE_URL must start with postgresql://")
host = p.hostname or (u.parse_qs(p.query).get("host") or [""])[0]
if p.password or (host and not host.startswith("/")):
    sys.exit("DATABASE_URL must use the local socket without a password (peer authentication)")
print((p.username or "") or "-", p.path.lstrip("/") or "-")
') || fail "DATABASE_URL in web/.env is not a local-socket PostgreSQL URL"
    read -r role db <<<"$parsed"
    [[ "$role" != "-" ]] || role=$run_as
    [[ "$db" != "-" ]] || fail "DATABASE_URL has no database name"
    [[ "$role" =~ ^[a-z_][a-z0-9_]{0,62}$ && "$db" =~ ^[a-z_][a-z0-9_]{0,62}$ ]] || fail "role and database names must be lowercase letters, digits and underscore"
    [[ "$role" == "$run_as" ]] || fail "peer authentication needs the database role ($role) to equal the service user ($run_as)"
    postgres_cluster_ready
    systemctl enable --now postgresql || fail "could not start the postgresql service"
    for i in $(seq 1 30); do
        (cd / && runuser -u postgres -- psql -X -qAt -c 'SELECT 1' >/dev/null 2>&1) && break
        sleep 1
    done
    (cd / && runuser -u postgres -- psql -X -qAt -c 'SELECT 1' >/dev/null) || fail "PostgreSQL does not accept connections"
    local created=
    if [[ $(cd / && runuser -u postgres -- psql -X -qAt -c "SELECT 1 FROM pg_roles WHERE rolname='$role'") != 1 ]]; then
        (cd / && runuser -u postgres -- psql -X -qAt -c "CREATE ROLE \"$role\" LOGIN") || fail "could not create role $role"
        created="role "
    fi
    if [[ $(cd / && runuser -u postgres -- psql -X -qAt -c "SELECT 1 FROM pg_database WHERE datname='$db'") != 1 ]]; then
        (cd / && runuser -u postgres -- psql -X -qAt -c "CREATE DATABASE \"$db\" OWNER \"$role\"") || fail "could not create database $db"
        created="${created}database "
    fi
    if [[ -n "$created" ]]; then report postgres ok "created ${created}for $role/$db"; else report postgres skip "role $role and database $db already exist"; fi
}

step_deps() {
    need_node
    command -v python3 >/dev/null || fail "python3 is missing"
    install -d -o "$run_as" -m 700 "$repo/server/state"
    if [[ ! -x "$repo/server/.venv/bin/python" ]]; then
        as_user "$repo/server" python3 -m venv .venv || fail "python3 -m venv failed (install python3-venv)"
    fi
    as_user "$repo/server" .venv/bin/pip install --disable-pip-version-check -r requirements.txt || fail "pip install failed"
    as_user "$repo/server/whatsapp-web" npm ci --omit=dev --omit=optional --no-audit --no-fund || fail "npm ci failed in server/whatsapp-web"
    as_user "$repo/server/telegram" npm ci --omit=dev --no-audit --no-fund || fail "npm ci failed in server/telegram"
    as_user "$repo/web/api" npm ci --no-audit --no-fund || fail "npm ci failed in web/api"
    as_user "$repo/web/api" npm run build || fail "web/api build failed"
    as_user "$repo/web/frontend" npm ci --no-audit --no-fund || fail "npm ci failed in web/frontend"
    as_user "$repo/web/frontend" npm run build || fail "web/frontend build failed"
    report deps ok "server venv and four npm projects installed, web/api and web/frontend built"
}

render_unit() { # render_unit TEMPLATE: the templates ship with the owner's original paths; replace them with this server's
    local src=$1
    local -a expr=(-e "s#/home/dev/\.nvm/versions/node/v24\.13\.0/bin/node#$node_bin#g")
    case $node_root in
        /home/*|/root/*) expr+=(-e "s#/home/dev/\.nvm/versions/node/v24\.13\.0#$node_root#g") ;;
        # A Node outside /home needs no bind into the tmpfs home, so drop that entry.
        *) expr+=(-e 's#^BindReadOnlyPaths=/home/dev/\.nvm/versions/node/v24\.13\.0 #BindReadOnlyPaths=#') ;;
    esac
    expr+=(-e "s#/home/dev/Projects/hellfire-ass#$repo#g" -e "s#^User=dev\$#User=$run_as#")
    sed "${expr[@]}" "$src"
}

step_units() {
    local unit src out tmp enabled=()
    need_node
    require_env web/.env server/.env
    [[ -f "$repo/server/device-public.pem" ]] || log "WARNING: server/device-public.pem is missing; the relays will report not ready until the phone's public key is placed there"
    local f
    for f in server/.env.relay-whatsapp server/.env.relay-telegram server/.env.worker-whatsapp server/.env.worker-telegram; do
        [[ -f "$repo/$f" ]] && secure_env_file "$repo/$f"
    done
    [[ -f "$repo/web/api/dist/src/main.js" && -d "$repo/web/frontend/.next" ]] || fail "web/api or web/frontend is not built; run the deps step"
    [[ -x "$repo/server/.venv/bin/uvicorn" ]] || fail "server/.venv is missing; run the deps step"
    install -d -o "$run_as" -m 700 "$repo/server/state"
    install -d -o "$run_as" -m 755 "$repo/web/frontend/.next/cache"
    tmp=$(mktemp -d)
    cleanup_paths+=("$tmp")
    for unit in hellfire-web-api hellfire-web-frontend; do
        render_unit "$repo/web/systemd/$unit.service" >"$tmp/$unit.service"
    done
    for unit in hellfire-relay hellfire-relay-telegram hellfire-whatsapp-web hellfire-telegram; do
        render_unit "$repo/server/systemd/$unit.service" >"$tmp/$unit.service"
    done
    if grep -qE '@[A-Z_]+@' "$tmp"/*.service; then fail "unit rendering left a placeholder"; fi
    if [[ "$node_bin" != /home/dev/.nvm/versions/node/v24.13.0/bin/node ]] && grep -q 'versions/node/v24\.13\.0' "$tmp"/*.service; then fail "unit rendering left the original node path"; fi
    for out in "$tmp"/*.service; do install -m 644 "$out" "/etc/systemd/system/$(basename "$out")"; done
    systemctl daemon-reload
    enabled=(hellfire-web-api hellfire-web-frontend hellfire-relay hellfire-relay-telegram)
    [[ -f "$repo/server/.env.worker-whatsapp" ]] && enabled+=(hellfire-whatsapp-web)
    [[ -f "$repo/server/.env.worker-telegram" ]] && enabled+=(hellfire-telegram)
    for unit in "${enabled[@]}"; do
        systemctl enable "$unit" >/dev/null 2>&1 || fail "could not enable $unit"
        systemctl restart "$unit" || fail "could not start $unit (journalctl -u $unit)"
    done
    report units ok "installed 6 units, running: ${enabled[*]}"
}

# ---- nginx -------------------------------------------------------------------------------------------------------
site= link=
nginx_layout() {
    local conf=/etc/nginx/nginx.conf
    [[ -f $conf ]] || fail "nginx is not installed (run with --install-packages)"
    if grep -qE '^[[:space:]]*include[[:space:]]+(/etc/nginx/)?sites-enabled/' "$conf"; then
        mkdir -p /etc/nginx/sites-available /etc/nginx/sites-enabled
        site=/etc/nginx/sites-available/hellfire.public.conf link=/etc/nginx/sites-enabled/hellfire.public.conf
        return
    fi
    if ! grep -qE '^[[:space:]]*include[[:space:]]+(/etc/nginx/)?conf\.d/\*\.conf' "$conf"; then
        log "nginx.conf includes neither sites-enabled nor conf.d; adding a conf.d include (backup: $conf.hellfire-backup)"
        cp -n "$conf" "$conf.hellfire-backup"
        sed -i '0,/^[[:space:]]*http[[:space:]]*{/s##&\n    include /etc/nginx/conf.d/*.conf;#' "$conf"
    fi
    mkdir -p /etc/nginx/conf.d
    site=/etc/nginx/conf.d/hellfire.public.conf link=
}

has_cert() { [[ -s "/etc/letsencrypt/live/$domain/fullchain.pem" ]]; }

other_default_server() { # true when a config other than ours already declares a default_server
    nginx -T 2>/dev/null | awk -v ours="$site:" '/^# configuration file /{skip = ($4 == ours)} !skip && /^[[:space:]]*listen[^#]*default_server/{f=1} END{exit !f}'
}

render_site() { # render_site WITH_TLS WITH_DEFAULT
    local -a expr=(-e "s#@HELLFIRE_DOMAIN@#$domain#g")
    (($1)) || expr+=(-e '/^# BEGIN TLS$/,/^# END TLS$/d')
    (($2)) || expr+=(-e '/^# BEGIN DEFAULT$/,/^# END DEFAULT$/d')
    sed "${expr[@]}" "$template"
}

install_site() { # install_site WITH_TLS ; sets site_note
    local tls=$1 withdef=1 tmp backup=
    [[ -f "$template" ]] || fail "template web/nginx/hellfire.public.conf.template is missing"
    nginx_layout
    # The distro's stock site is itself a default_server and would clash with the catch-all below.
    if [[ -L /etc/nginx/sites-enabled/default ]]; then
        log "Disabling the distro's stock nginx site (sites-enabled/default)"
        rm -f /etc/nginx/sites-enabled/default
    fi
    other_default_server && withdef=0
    tmp=$(mktemp)
    render_site "$tls" "$withdef" >"$tmp"
    if grep -q '@HELLFIRE' "$tmp"; then rm -f "$tmp"; fail "nginx rendering left a placeholder"; fi
    mkdir -p "$WEBROOT"
    if [[ -f "$site" ]]; then backup=$(mktemp); cp "$site" "$backup"; fi
    if [[ -f "$site" ]] && cmp -s "$tmp" "$site"; then
        site_note="unchanged"
    else
        install -m 644 "$tmp" "$site"
        site_note="updated"
    fi
    rm -f "$tmp"
    [[ -z "$link" ]] || ln -sfn "$site" "$link"
    if ! nginx -t >/dev/null 2>&1; then
        nginx -t || true
        if [[ -n "$backup" ]]; then install -m 644 "$backup" "$site"; else rm -f "$site" "$link"; fi
        fail "nginx -t rejected the rendered site"
    fi
    rm -f "${backup:-}"
    systemctl enable nginx >/dev/null 2>&1 || true
    if systemctl is-active --quiet nginx; then systemctl reload nginx; else systemctl start nginx; fi
}

step_nginx() {
    local tls=0
    has_cert && tls=1
    install_site "$tls"
    if ((tls)); then report nginx ok "site $site_note with TLS for $domain"; else report nginx ok "site $site_note, HTTP only until the certificate is issued"; fi
}

# ---- certificate -------------------------------------------------------------------------------------------------
check_dns() {
    local resolved public ip
    resolved=$(getent ahostsv4 "$domain" 2>/dev/null | awk '{print $1}' | sort -u | tr '\n' ' ' || true)
    for ip in https://api.ipify.org https://ifconfig.me/ip; do
        public=$(curl -4 -fsS --max-time 8 "$ip" 2>/dev/null || true)
        [[ "$public" =~ ^[0-9.]+$ ]] && break
        public=
    done
    if [[ -z "$resolved" ]]; then
        log "WARNING: $domain does not resolve yet; Let's Encrypt will fail until its DNS A record points at this server"
    elif [[ -z "$public" ]]; then
        log "WARNING: could not determine this server's public IP; make sure $domain ($resolved) points here and ports 80/443 are forwarded"
    elif [[ " $resolved" != *" $public "* ]]; then
        log "WARNING: $domain resolves to $resolved but this server's public IP is $public; fix the DNS record or router forward before relying on the certificate"
    else
        log "DNS check: $domain resolves to this server ($public)"
    fi
}

step_cert() {
    local -a args
    command -v certbot >/dev/null 2>&1 || fail "certbot is not installed (run with --install-packages)"
    nginx_layout
    [[ -f "$site" ]] || install_site 0
    check_dns
    args=(certonly --webroot -w "$WEBROOT" -d "$domain" --non-interactive --agree-tos --keep-until-expiring)
    if [[ -n "$email" ]]; then args+=(--email "$email"); else args+=(--register-unsafely-without-email); fi
    certbot "${args[@]}" || fail "certbot could not issue a certificate (check the DNS record and that port 80 reaches this server)"
    mkdir -p /etc/letsencrypt/renewal-hooks/deploy
    printf '#!/bin/sh\nsystemctl reload nginx\n' >/etc/letsencrypt/renewal-hooks/deploy/hellfire-nginx.sh
    chmod 755 /etc/letsencrypt/renewal-hooks/deploy/hellfire-nginx.sh
    if ! { systemctl enable --now certbot-renew.timer >/dev/null 2>&1 || systemctl enable --now certbot.timer >/dev/null 2>&1; }; then
        log "WARNING: no certbot timer found; schedule 'certbot renew' yourself"
    fi
    install_site 1
    report cert ok "certificate for $domain in place, nginx serving TLS, renewal hook installed"
}

# ---- health ------------------------------------------------------------------------------------------------------
http_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$@" || true; }

wait_for_code() { # wait_for_code DESCRIPTION OK_REGEX curl-args... ; retries while the services start
    local desc=$1 ok=$2 i code; shift 2
    for i in $(seq 1 15); do
        code=$(http_code "$@")
        [[ "$code" =~ $ok ]] && { log "$desc: HTTP $code"; return 0; }
        sleep 2
    done
    fail "$desc answered HTTP $code"
}

step_health() {
    local unit units=(hellfire-web-api hellfire-web-frontend hellfire-relay hellfire-relay-telegram)
    [[ -f "$repo/server/.env.worker-whatsapp" ]] && units+=(hellfire-whatsapp-web)
    [[ -f "$repo/server/.env.worker-telegram" ]] && units+=(hellfire-telegram)
    for unit in "${units[@]}" nginx; do
        systemctl is-active --quiet "$unit" || fail "$unit is not active (journalctl -u $unit)"
    done
    nginx -t >/dev/null 2>&1 || fail "nginx -t failed"
    wait_for_code "web site on 127.0.0.1:3910 /login" '^200$' http://127.0.0.1:3910/login
    if has_cert; then
        wait_for_code "https://$domain/login" '^200$' --resolve "$domain:443:127.0.0.1" "https://$domain/login"
        # A relay route that needs a token: anything but not-found or a proxy failure proves nginx reaches the relay.
        wait_for_code "https://$domain/whatsapp/device/events" '^(2|3|4)[0-9][0-9]$' --resolve "$domain:443:127.0.0.1" "https://$domain/whatsapp/device/events"
        [[ $(http_code --resolve "$domain:443:127.0.0.1" "https://$domain/whatsapp/health") == 404 ]] || fail "/whatsapp/health is published (expected 404)"
        report health ok "units active, nginx ok, https://$domain answers, /whatsapp/health is 404"
    else
        wait_for_code "relay on 127.0.0.1:8080 /health" '^200$' http://127.0.0.1:8080/health
        report health ok "units active, nginx ok, local site answers; HTTPS not checked (no certificate yet)"
    fi
}

if [[ -n "$render_to" ]]; then
    [[ "$node_bin_arg" =~ ^/[A-Za-z0-9._/-]+/bin/node$ ]] || die_usage "--render-to needs --node-bin /path/to/bin/node"
    node_bin=$node_bin_arg node_dir=$(dirname "$node_bin_arg") node_root=$(dirname "$(dirname "$node_bin_arg")")
    mkdir -p "$render_to"
    for u in "$repo"/web/systemd/*.service "$repo"/server/systemd/*.service; do render_unit "$u" >"$render_to/$(basename "$u")"; done
    render_site 0 1 >"$render_to/site-http.conf"
    render_site 1 1 >"$render_to/site-tls.conf"
    render_site 1 0 >"$render_to/site-tls-nodefault.conf"
    exit 0
fi

# ---- run ---------------------------------------------------------------------------------------------------------
for s in "${STEPS[@]}"; do
    current_step=$s reported=0
    if ! is_selected "$s"; then report "$s" skip "not selected"; continue; fi
    case $s in
        packages) if ((install_packages)); then step_packages; else report packages skip "--install-packages not given"; fi ;;
        cert) if ((skip_cert)); then report cert skip "--skip-cert given"; else step_cert; fi ;;
        *) "step_$s" ;;
    esac
    ((reported)) || fail "step finished without a result"
done
