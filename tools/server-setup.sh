#!/usr/bin/env bash
# Sets up (or updates) the public HTTPS site on the HellFire server over SSH. Idempotent: safe to re-run.
#   tools/server-setup.sh --host SSH_ALIAS --domain DOMAIN [--email ADDRESS] [--remote-repo PATH] [--install-certbot] [--dry-run]
# Needs: ssh access with passwordless-capable sudo on the server, the repo checked out there (default ~/Projects/hellfire-ass),
# nginx installed, and the server's own private env files already in place (this script never copies secrets).
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
usage() { echo "Usage: server-setup.sh --host SSH_ALIAS --domain DOMAIN [--email ADDRESS] [--remote-repo PATH] [--install-certbot] [--dry-run]" >&2; exit 2; }

host= domain= email= remote_repo=/home/dev/Projects/hellfire-ass install_certbot=0 dry_run=0
while (($#)); do
    case "$1" in
        --host) host="${2:?}"; shift 2 ;;
        --domain) domain="${2:?}"; shift 2 ;;
        --email) email="${2:?}"; shift 2 ;;
        --remote-repo) remote_repo="${2:?}"; shift 2 ;;
        --install-certbot) install_certbot=1; shift ;;
        --dry-run) dry_run=1; shift ;;
        *) usage ;;
    esac
done
[[ -n "$host" && -n "$domain" ]] || usage
[[ "$host" =~ ^[A-Za-z0-9._@-]+$ && "$host" != -* ]] || { echo "Unsupported SSH host or alias." >&2; exit 2; }
[[ "$domain" =~ ^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$ ]] || { echo "DOMAIN must be a lowercase host name such as hellfire.mydomain.com." >&2; exit 2; }
[[ "$remote_repo" =~ ^/[A-Za-z0-9._/-]+$ ]] || { echo "--remote-repo must be an absolute path without spaces." >&2; exit 2; }
[[ -z "$email" || "$email" =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+$ ]] || { echo "Unsupported --email." >&2; exit 2; }

template="$repo_dir/web/nginx/hellfire.public.conf.template"
site=/etc/nginx/sites-available/hellfire.public.conf
webroot=/var/www/certbot
units_web=(hellfire-web-api hellfire-web-frontend)
units_relay=(hellfire-relay hellfire-relay-telegram)

remote() { # remote 'command'  (run on the server through ssh)
    if ((dry_run)); then echo "ssh $host -- $1"; else ssh -- "$host" "$1"; fi
}
render() { sed "s/@HELLFIRE_DOMAIN@/$domain/g" "$template"; }
render_without_tls() { render | sed '/^# BEGIN TLS$/,/^# END TLS$/d'; }
send_site() { # send_site 'render function' : writes the rendered site to the server
    if ((dry_run)); then echo "$1 | ssh $host -- sudo tee $site >/dev/null"; else "$1" | ssh -- "$host" "sudo tee $site >/dev/null"; fi
}
have_cert() { ((dry_run)) && return 1; ssh -- "$host" "sudo test -s /etc/letsencrypt/live/$domain/fullchain.pem"; }

echo "== Prerequisites on $host"
remote "command -v nginx >/dev/null && command -v curl >/dev/null && command -v systemctl >/dev/null || { echo 'nginx, curl and systemd are required on the server.' >&2; exit 1; }"
remote "test -d $remote_repo/web && test -d $remote_repo/server || { echo 'Repo checkout not found at $remote_repo.' >&2; exit 1; }"
remote "test -f /etc/nginx/sites-enabled/hellfire.local.conf || { echo 'Install and enable web/nginx/hellfire.local.conf first (it holds the catch-all default servers).' >&2; exit 1; }"
echo "Private files that must already exist on the server (this script never copies them):"
echo "  $remote_repo/web/.env, $remote_repo/server/.env (+ optional .env.relay-whatsapp, .env.relay-telegram, .env.worker-*)"
for f in web/.env server/.env; do remote "test -f $remote_repo/$f || { echo 'Missing $remote_repo/$f' >&2; exit 1; }"; done

echo "== certbot"
if ! ((dry_run)) && ssh -- "$host" "command -v certbot >/dev/null"; then :
elif ((install_certbot)); then
    remote "if ! command -v certbot >/dev/null; then if command -v pacman >/dev/null; then sudo pacman -S --needed --noconfirm certbot; elif command -v apt-get >/dev/null; then sudo apt-get install -y certbot; elif command -v dnf >/dev/null; then sudo dnf install -y certbot; else echo 'No supported package manager; install certbot manually.' >&2; exit 1; fi; fi"
else
    ((dry_run)) && echo "(dry run: would require certbot, or --install-certbot)" || { echo "certbot is missing on $host. Re-run with --install-certbot to install it with the distro package manager." >&2; exit 1; }
fi

echo "== nginx site for $domain"
remote "sudo mkdir -p $webroot"
if ! have_cert; then
    echo "No certificate yet: installing the HTTP-only part first so Let's Encrypt can validate."
    send_site render_without_tls
    remote "sudo ln -sf $site /etc/nginx/sites-enabled/hellfire.public.conf && sudo nginx -t && sudo systemctl reload nginx"
fi
cert_args="--webroot -w $webroot -d $domain --non-interactive --agree-tos --keep-until-expiring"
if [[ -n "$email" ]]; then cert_args="$cert_args --email $email"; else cert_args="$cert_args --register-unsafely-without-email"; fi
remote "sudo certbot certonly $cert_args"
send_site render
remote "sudo ln -sf $site /etc/nginx/sites-enabled/hellfire.public.conf && sudo nginx -t && sudo systemctl reload nginx"
echo "== certificate renewal"
remote "sudo mkdir -p /etc/letsencrypt/renewal-hooks/deploy && printf '#!/bin/sh\nsystemctl reload nginx\n' | sudo tee /etc/letsencrypt/renewal-hooks/deploy/hellfire-nginx.sh >/dev/null && sudo chmod 755 /etc/letsencrypt/renewal-hooks/deploy/hellfire-nginx.sh"
remote "sudo systemctl enable --now certbot-renew.timer 2>/dev/null || sudo systemctl enable --now certbot.timer 2>/dev/null || echo 'No certbot timer found; schedule certbot renew yourself.' >&2"

echo "== systemd units"
for unit in "${units_web[@]}"; do src="$remote_repo/web/systemd/$unit.service"
    remote "sed 's#/home/dev/Projects/hellfire-ass#$remote_repo#g' $src | sudo tee /etc/systemd/system/$unit.service >/dev/null"
done
for unit in "${units_relay[@]}"; do src="$remote_repo/server/systemd/$unit.service"
    remote "sed 's#/home/dev/Projects/hellfire-ass#$remote_repo#g' $src | sudo tee /etc/systemd/system/$unit.service >/dev/null"
done
remote "sudo systemctl daemon-reload && sudo systemctl enable --now ${units_web[*]} ${units_relay[*]}"
echo "Not enabled here: hellfire-whatsapp-web / hellfire-telegram capture workers (need their own worker env files and a pairing step)."

echo "== Health checks"
for unit in "${units_web[@]}" "${units_relay[@]}" nginx; do remote "systemctl is-active --quiet $unit && echo 'active: $unit' || { echo 'NOT active: $unit' >&2; exit 1; }"; done
remote "curl -fsS -o /dev/null --max-time 10 http://127.0.0.1:3910/login && echo 'web site answers on 3910'"
remote "curl -fsS -o /dev/null --max-time 10 --resolve $domain:443:127.0.0.1 https://$domain/login && echo 'https://$domain/login answers with a valid certificate'"
remote "test \"\$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 --resolve $domain:443:127.0.0.1 https://$domain/whatsapp/health)\" = 404 && echo '/whatsapp/health is not published (404)'"
echo "Done. From outside your network also check: https://$domain/login and that http://$domain redirects to it."
echo "Phone: web sync https://$domain, guard https://$domain, WhatsApp https://$domain/whatsapp, Telegram https://$domain/telegram"
