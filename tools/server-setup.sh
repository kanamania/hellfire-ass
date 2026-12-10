#!/usr/bin/env bash
# Provisions (or updates) a HellFire server from a PC over SSH. Idempotent: safe to re-run.
#   tools/server-setup.sh --host SSH_ALIAS --domain DOMAIN [--email ADDRESS] [--remote-repo PATH] [--repo-url URL] [--ref REF]
#                         [--install-certbot] [--skip-cert] [--dry-run]
# It clones or fetches the repo on the server, then runs tools/provision-remote.sh there (the same script the phone uses),
# so all provisioning logic lives in that one file. The server's private env files (web/.env, server/.env, ...) must already
# exist in the remote repo: this script never copies secrets. --install-certbot also installs nginx, PostgreSQL and the
# other packages (provision-remote.sh --install-packages). Needs ssh access and sudo on the server.
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
usage() { echo "Usage: server-setup.sh --host SSH_ALIAS --domain DOMAIN [--email ADDRESS] [--remote-repo PATH] [--repo-url URL] [--ref REF] [--install-certbot] [--skip-cert] [--dry-run]" >&2; exit 2; }

host= domain= email= remote_repo=/home/dev/Projects/hellfire-ass repo_url= ref= install_packages=0 skip_cert=0 dry_run=0
while (($#)); do
    case "$1" in
        --host) host="${2:?}"; shift 2 ;;
        --domain) domain="${2:?}"; shift 2 ;;
        --email) email="${2:?}"; shift 2 ;;
        --remote-repo) remote_repo="${2:?}"; shift 2 ;;
        --repo-url) repo_url="${2:?}"; shift 2 ;;
        --ref) ref="${2:?}"; shift 2 ;;
        --install-certbot) install_packages=1; shift ;;
        --skip-cert) skip_cert=1; shift ;;
        --dry-run) dry_run=1; shift ;;
        *) usage ;;
    esac
done
[[ -n "$host" && -n "$domain" ]] || usage
[[ "$host" =~ ^[A-Za-z0-9._@-]+$ && "$host" != -* ]] || { echo "Unsupported SSH host or alias." >&2; exit 2; }
[[ "$domain" =~ ^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$ ]] || { echo "DOMAIN must be a lowercase host name such as hellfire.mydomain.com." >&2; exit 2; }
[[ "$remote_repo" =~ ^/[A-Za-z0-9._/-]+$ && "$remote_repo" != *..* ]] || { echo "--remote-repo must be an absolute path without spaces." >&2; exit 2; }
[[ -z "$email" || "$email" =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+$ ]] || { echo "Unsupported --email." >&2; exit 2; }
[[ -z "$ref" || "$ref" =~ ^[A-Za-z0-9._/-]+$ && "$ref" != -* ]] || { echo "Unsupported --ref." >&2; exit 2; }
if [[ -z "$repo_url" ]]; then
    # A fresh server has no SSH key for GitHub, so only an https origin is reused.
    repo_url=$(git -C "$repo_dir" remote get-url origin 2>/dev/null || true)
    [[ "$repo_url" == https://* ]] || repo_url=https://github.com/kanamania/hellfire-ass.git
fi
[[ "$repo_url" =~ ^(https://|ssh://|git@)[A-Za-z0-9._@:/~+-]+$ && "$repo_url" != -* ]] || { echo "Unsupported --repo-url." >&2; exit 2; }

remote() { # remote 'command'  (run on the server through ssh)
    if ((dry_run)); then echo "ssh $host -- $1"; else ssh -- "$host" "$1"; fi
}

echo "== Repo on $host: $remote_repo"
remote "if [ -d $remote_repo/.git ]; then git -C $remote_repo fetch --prune origin; else git clone $repo_url $remote_repo; fi"
if [[ -n "$ref" ]]; then
    remote "git -C $remote_repo checkout --detach $ref 2>/dev/null || git -C $remote_repo checkout --detach origin/$ref"
else
    remote "if [ \"\$(git -C $remote_repo rev-parse --abbrev-ref HEAD)\" != HEAD ]; then git -C $remote_repo merge --ff-only @{u}; fi"
fi

args="--repo-dir $remote_repo --domain $domain"
[[ -z "$email" ]] || args="$args --email $email"
((install_packages)) && args="$args --install-packages"
((skip_cert)) && args="$args --skip-cert"
echo "== Provisioning (lines starting with HF-STEP report each step)"
remote "sudo bash $remote_repo/tools/provision-remote.sh $args --run-as \"\$(id -un)\""
echo "Done. From outside your network also check: https://$domain/login and that http://$domain redirects to it."
echo "Phone: web sync https://$domain, guard https://$domain, WhatsApp https://$domain/whatsapp, Telegram https://$domain/telegram"
