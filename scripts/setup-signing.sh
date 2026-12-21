#!/usr/bin/env bash
set -euo pipefail
umask 077
repo=Ceragon80/WatchRelay
export GH_HOST=github.com
dir="$HOME/.watchrelay-signing"
mkdir -p "$dir"
chmod 700 "$dir"
cd "$dir"
exec 9>.lock
flock -n 9 || exit 1
gh auth status --hostname github.com >/dev/null 2>&1 || gh auth login --hostname github.com --web --git-protocol https
test "$(gh api user --jq .login)" = Ceragon80 || { echo 'Нужен аккаунт Ceragon80'; exit 1; }
secrets=$(gh secret list -R "$repo" --json name --jq '.[].name')
pin=$(gh variable list -R "$repo" --json name,value --jq '.[] | select(.name=="WATCHRELAY_CERT_SHA256") | .value')
if [[ ! -f relay.p12 ]]; then
  if [[ -n "$pin" || -e password ]] || grep -Eq '^(SIGN_STORE|SIGN_PASSWORD|SIGN_ALIAS)$' <<<"$secrets"; then
    echo 'Уже есть настройки подписи. Восстановите резервную копию ключа. Ничего не заменено.'
    exit 1
  fi
  openssl rand -hex 32 > password
  trap 'rm -f tmp.key tmp.crt tmp.p12' EXIT
  openssl req -new -x509 -newkey rsa:3072 -days 12000 -sha256 -subj '/CN=WatchRelay Android/'     -keyout tmp.key -passout file:password -out tmp.crt
  openssl pkcs12 -export -in tmp.crt -inkey tmp.key -passin file:password -name watchrelay -out tmp.p12 -passout file:./password
  mv tmp.p12 relay.p12
  rm -f tmp.key tmp.crt
fi
cert=$(openssl pkcs12 -in relay.p12 -passin file:password -clcerts -nokeys | openssl x509 -outform DER | sha256sum | cut -d' ' -f1)
echo "SHA-256 сертификата $cert"
if [[ -n "$pin" && "$pin" != "$cert" ]]; then echo 'Сертификат отличается. Остановка.'; exit 1; fi
if [[ -z "$pin" ]]; then
  if grep -Eq '^(SIGN_STORE|SIGN_PASSWORD|SIGN_ALIAS)$' <<<"$secrets"; then echo 'Есть ключ без контрольного отпечатка. Остановка.'; exit 1; fi
  gh variable set WATCHRELAY_CERT_SHA256 -R "$repo" --body "$cert"
fi
base64 < relay.p12 | tr -d '\n' | gh secret set SIGN_STORE -R "$repo"
tr -d '\n' < password | gh secret set SIGN_PASSWORD -R "$repo"
printf watchrelay | gh secret set SIGN_ALIAS -R "$repo"
gh workflow run android.yml -R "$repo" --ref main
echo 'Сборка запрошена. Сохраните relay.p12 и password из ~/.watchrelay-signing в защищённой резервной копии.'
