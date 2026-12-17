#!/usr/bin/env bash
set -euo pipefail

REPO_NAME="${1:-masque-sni-finder-android}"
VISIBILITY="${2:-public}"

echo "============================================================"
echo "  انتشار اپ اندروید روی GitHub + بیلد خودکار APK"
echo "============================================================"

if [ ! -d ".git" ]; then
    git init -b main
fi

if [ -z "$(git config user.name || true)" ]; then
    read -rp "نام شما برای Git: " GIT_NAME
    git config user.name "$GIT_NAME"
fi
if [ -z "$(git config user.email || true)" ]; then
    read -rp "ایمیل Git شما: " GIT_EMAIL
    git config user.email "$GIT_EMAIL"
fi

git add -A
if ! git diff --cached --quiet; then
    git commit -m "feat: release MASQUE Real-Tunnel SNI Finder Android App v2.0.0"
fi

if command -v gh >/dev/null 2>&1; then
    if ! gh auth status >/dev/null 2>&1; then
        gh auth login
    fi
    if git remote get-url origin >/dev/null 2>&1; then
        git push -u origin main
    else
        gh repo create "$REPO_NAME" --"$VISIBILITY" --source=. --remote=origin --push \
            --description "Android RTL Persian MASQUE Real-Tunnel SNI Finder (H2/TCP + H3/QUIC) with Auto-Failover"
    fi
else
    read -rp "نام کاربری GitHub شما: " GH_USER
    read -rsp "توکن GitHub (PAT با دسترسی repo و workflow): " GH_TOKEN
    echo ""
    curl -fsSL -X POST \
        -H "Authorization: Bearer ${GH_TOKEN}" \
        -H "Accept: application/vnd.github+json" \
        https://api.github.com/user/repos \
        -d "{\"name\":\"${REPO_NAME}\",\"private\":$([ "$VISIBILITY" = "private" ] && echo true || echo false)}" \
        >/dev/null || true

    git remote remove origin >/dev/null 2>&1 || true
    git remote add origin "https://github.com/${GH_USER}/${REPO_NAME}.git"
    git push -u "https://${GH_USER}:${GH_TOKEN}@github.com/${GH_USER}/${REPO_NAME}.git" main
fi

git tag -f v2.0.0
git push origin v2.0.0 --force 2>/dev/null || true

echo ""
echo "[✔] کد روی GitHub منتشر شد! حدود ۳ دقیقه دیگر فایل MasqueSNIFinder-universal.apk در بخش Actions و Releases آماده دانلود است."
