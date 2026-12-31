#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'HELP'
用法：./scripts/release_apk.sh [选项]
默认测试并构建 debug 安装包，推送当前分支并在 97SmallSKY/QiFei 发布 GitHub Release。
  --version X.Y.Z       更新版本名和 README 标题，构建号默认加一
  --version-code N      指定正整数构建号，也可单独使用
  --variant debug|release  默认 debug，覆盖安装需要沿用原签名
  --title 文本          默认 QiFei v<版本名>
  --notes 文本          发布说明，默认取最近 v* 标签之后的非合并提交
  --notes-file 路径     从公开文件读取发布说明，与 --notes 二选一，禁止使用项目 .env
  --apk-base-url URL    自建 HTTPS 下载目录，默认使用 GitHub 附件
  --sync-aws            另将安装包和自建更新清单同步到 AWS
  --aws-host HOST       指定 SSH 主机，默认 aws
  --skip-tests          跳过单元测试
  --skip-publish        跳过 Git 提交和 GitHub 发布，显式指定 --sync-aws 时仍同步
  --overwrite           覆盖同名 APK 并更新标题和说明，已有不同名 APK 时退出
  --allow-dirty         允许未提交改动，不自动提交版本修改，只推送已有提交
  --dry-run             只预览，不修改文件、不构建、不推送
  -h, --help            显示帮助
HELP
}

die() { printf '错误：%s\n' "$*" >&2; exit 1; }

version='' code='' variant=debug title='' base_url='' notes_file=''
unset notes
skip_tests=0 skip_publish=0 overwrite=0 allow_dirty=0 dry_run=0
sync_aws=0 aws_host=aws
while (($#)); do
  case "$1" in
    --version|--version-code|--variant|--title|--notes|--notes-file|--apk-base-url|--aws-host)
      [[ $# -ge 2 && -n $2 && $2 != --* ]] || die "$1 缺少参数"
      case "$1" in
        --version) version=$2 ;;
        --version-code) code=$2 ;;
        --variant) variant=$2 ;;
        --title) title=$2 ;;
        --notes) notes=$2 ;;
        --notes-file) notes_file=$2 ;;
        --apk-base-url) base_url=$2 ;;
        --aws-host) aws_host=$2 ;;
      esac
      shift ;;
    --skip-tests) skip_tests=1 ;;
    --sync-aws) sync_aws=1 ;;
    --skip-publish) skip_publish=1 ;;
    --overwrite) overwrite=1 ;;
    --allow-dirty) allow_dirty=1 ;;
    --dry-run) dry_run=1 ;;
    -h|--help) usage; exit 0 ;;
    *) die "未知选项：$1" ;;
  esac
  shift
done
[[ $variant == debug || $variant == release ]] || die "构建类型只能为 debug 或 release"
[[ $aws_host =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.@-]*$ ]] || die "AWS 主机名无效"
[[ -z $notes_file || -z ${notes:-} ]] || die "--notes 和 --notes-file 只能选一个"
project_dir="$(dirname "$0")/.."
if [[ -n $notes_file ]]; then
  [[ -f $notes_file && -r $notes_file ]] || die "无法读取发布说明文件"
  [[ ! $notes_file -ef "$project_dir/.env" ]] || die "禁止使用项目 .env 作为发布说明"
  notes=$(cat < "$notes_file")
fi
cd "$project_dir"
command -v python3 >/dev/null || die "需要 Python 3"
repo=97SmallSKY/QiFei
repo_url="https://github.com/$repo"
if (( !dry_run && !skip_publish )); then
  # origin 可单独配置推送地址。只接受唯一的启悱推送目标。
  origin=$(git remote get-url --push --all origin) || die "无法读取 origin 推送地址"
  origin=${origin%/}
  case "${origin%.git}" in
    "$repo_url"|"git@github.com:$repo"|"ssh://git@github.com/$repo") ;;
    *) die "origin 必须只推送到 $repo_url" ;;
  esac
  if (( !allow_dirty )); then
    changes=$(git status --porcelain)
    [[ -z $changes ]] || die "请先提交工作区改动，或指定 --allow-dirty"
  fi
  export GH_HOST=github.com
  gh auth status --hostname github.com >/dev/null 2>&1 || die "请安装 GitHub CLI 并运行 gh auth login"
fi

versions=$(python3 - "$version" "$code" "$base_url" <<'PY'
from pathlib import Path
import re, sys
from urllib.parse import urlsplit

name, code, base = sys.argv[1:]
if base:
    url = urlsplit(base)
    if (url.scheme != 'https' or not url.hostname or url.username is not None
            or url.query or url.fragment or re.search(r'\s', base)):
        sys.exit('下载目录必须为不带凭据、查询参数或片段的 HTTPS 地址')
text = Path('app/build.gradle.kts').read_text(encoding='utf-8')
old = re.search(r'(?m)^[ \t]*versionName\s*=\s*"([^"]+)"', text)[1]
old_code = int(re.search(r'(?m)^[ \t]*versionCode\s*=\s*([0-9]+)', text)[1])
version = name or old
number = code or str(old_code + int(bool(name)))
if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+', version):
    sys.exit('版本名必须为 X.Y.Z')
if not re.fullmatch(r'[1-9][0-9]*', number) or int(number) > 2100000000:
    sys.exit('构建号必须为 1 至 2100000000 的整数')
print(version, number)
PY
)
bump=0
if [[ -n $version || -n $code ]]; then bump=1; fi
read -r version code <<< "$versions"
tag="v$version"
title=${title:-QiFei $tag}
filename="QiFei-$tag-$variant.apk"
DIST_APK="dist/$filename"
base_url=${base_url:-$repo_url/releases/download/$tag}
apk_url="${base_url%/}/$filename"
aws_dir=/opt/qifei-log-collector/updates
aws_url="https://43.163.106.82/qifei-logs/updates/$filename"
assemble=assembleDebug
if [[ $variant == release ]]; then assemble=assembleRelease; fi
flags=(--no-daemon --no-configuration-cache)
printf '启悱 %s（构建号 %s，%s）\n' "$tag" "$code" "$variant"
if (( dry_run )); then
  echo "预演，不会写文件或执行发布"
  if (( !skip_publish )); then
    echo "核对 origin 唯一推送目标为 $repo_url"
    echo "gh auth status --hostname github.com"
    echo "gh api repos/$repo/releases/tags/$tag --jq '.assets[].name'"
    if (( overwrite )); then echo "若已有文件名与 $filename 不同的 APK，停止发布"; fi
  fi
  if (( bump && !skip_publish && !allow_dirty )); then
    echo "git add app/build.gradle.kts README.md"
    echo "git commit -m 'chore(release): bump version to $tag'"
  fi
  if (( !skip_tests )); then echo "./gradlew testDebugUnitTest ${flags[*]}"; fi
  echo "QIFEI_BUILD_TIME_MS=<构建时间毫秒> ./gradlew $assemble ${flags[*]}"
  echo "校验签名、权限和 SHA-256，输出 $DIST_APK 和 dist/latest.json"
  echo "下载地址 $apk_url"
  if (( sync_aws )); then
    echo "使用 scp 和 ssh 同步到 $aws_host:$aws_dir/，校验安装包并备份 latest.json 为 latest.json.bak"
    echo "自建下载地址 $aws_url"
  fi
  if (( !skip_publish )); then
    echo "git push origin HEAD"
    if (( overwrite )); then
      echo "已有发布时执行 gh release upload $tag $DIST_APK --repo $repo --clobber"
      echo "gh release edit $tag --repo $repo --title <标题> --notes-file -"
    fi
    echo "新建时执行 gh release create $tag $DIST_APK --repo $repo --target HEAD提交号 --title <标题> --notes-file -"
  fi
  exit 0
fi

java17() {
  local major
  major=$("$1" -version 2>&1 | awk -F'"' '/version "/ {split($2, v, "."); print v[1]}') || return 1
  [[ $major =~ ^[0-9]+$ && $major -ge 17 ]]
}

if [[ -n ${JAVA_HOME:-} ]] && java17 "$JAVA_HOME/bin/java"; then
  export PATH="$JAVA_HOME/bin:$PATH"
elif java17 java; then
  unset JAVA_HOME
else
  unset JAVA_HOME
  for jdk in /opt/homebrew/opt/{openjdk,openjdk@21,openjdk@17}/libexec/openjdk.jdk/Contents/Home; do
    if [[ -x $jdk/bin/java ]] && java17 "$jdk/bin/java"; then JAVA_HOME=$jdk; break; fi
  done
  if [[ -z ${JAVA_HOME:-} && -x /usr/libexec/java_home ]]; then
    JAVA_HOME=$(/usr/libexec/java_home -v '17+' 2>/dev/null || true)
  fi
  [[ -n ${JAVA_HOME:-} ]] && java17 "$JAVA_HOME/bin/java" || die "请安装 Java 17 或更高版本"
  export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ -z ${ANDROID_HOME:-} ]]; then
  if [[ $OSTYPE == darwin* ]]; then sdk="$HOME/Library/Android/sdk"; else sdk="$HOME/Android/Sdk"; fi
  export ANDROID_HOME="${ANDROID_SDK_ROOT:-$sdk}"
fi
tools=$(python3 - "$ANDROID_HOME" <<'PY'
from pathlib import Path
import re, sys
folders = (p for p in (Path(sys.argv[1]) / 'build-tools').glob('*') if p.is_dir() and p.name[0].isdigit())
print(max(folders, key=lambda p: tuple(map(int, re.findall(r'\d+', p.name))), default=''))
PY
)
if [[ -n $tools ]]; then export PATH="$tools:$PATH"; fi

existing=0
if (( !skip_publish )); then
  if result=$(gh api "repos/$repo/releases/tags/$tag" --jq '.assets[].name' 2>&1); then
    (( overwrite )) || die "$tag 已发布。如需替换附件，请使用 --overwrite"
    # 启悱下载首个 APK，--clobber 只替换同名附件。
    while IFS= read -r asset; do
      if [[ $asset == *.[aA][pP][kK] && $asset != "$filename" ]]; then
        die "构建类型冲突：$tag 已有 $asset，本次为 $filename。请沿用原安装包文件名或发布新版本。"
      fi
    done <<< "$result"
    existing=1
  elif [[ $result != *"HTTP 404"* ]]; then
    die "无法查询 GitHub 发布记录，请检查网络和仓库权限"
  fi
fi
if [[ -z ${notes+x} ]]; then
  previous=$(git describe --tags --match 'v*' --abbrev=0 HEAD 2>/dev/null || true)
  notes=$(git log --no-merges --pretty=format:'- %s' "${previous:+$previous..}HEAD")
fi
# 发布检查通过后才写版本，避免遇到同名发布时留下未提交的改动。
if (( bump )); then
  python3 - "$version" "$code" <<'PYTHON'
from pathlib import Path
import re, sys

version, number = sys.argv[1:]
gradle = Path('app/build.gradle.kts')
text = gradle.read_text(encoding='utf-8')
name_pattern = r'(?m)^([ \t]*versionName\s*=\s*")([^"]+)(")'
code_pattern = r'(?m)^([ \t]*versionCode\s*=\s*)([0-9]+)\b'
old = re.search(name_pattern, text)[2]
updated = re.sub(name_pattern, rf'\g<1>{version}\g<3>', text, count=1)
updated = re.sub(code_pattern, rf'\g<1>{number}', updated, count=1)
gradle.write_text(updated, encoding='utf-8')
saved = gradle.read_text(encoding='utf-8')
if re.search(name_pattern, saved)[2] != version or re.search(code_pattern, saved)[2] != number:
    sys.exit('版本写入校验失败')
if version != old:
    readme = Path('README.md')
    lines = readme.read_text(encoding='utf-8').splitlines(keepends=True)
    if lines and lines[0].rstrip() == f'# 启悱 QiFei {old}':
        lines[0] = lines[0].replace(old, version)
        readme.write_text(''.join(lines), encoding='utf-8')
PYTHON
fi
if (( bump && !skip_publish && !allow_dirty )); then
  git add -- app/build.gradle.kts README.md
  if ! git diff --cached --quiet -- app/build.gradle.kts README.md; then
    git commit -m "chore(release): bump version to $tag" -- app/build.gradle.kts README.md
  fi
fi

if (( !skip_tests )); then
  echo "正在运行单元测试"
  ./gradlew testDebugUnitTest "${flags[@]}"
fi
times=$(python3 - <<'PY'
from datetime import datetime, timezone
now = datetime.now(timezone.utc).replace(microsecond=0)
print(now.strftime('%Y-%m-%dT%H:%M:%SZ'), int(now.timestamp()) * 1000)
PY
)
read -r PUBLISHED_AT_ISO BUILD_TIME_MS <<< "$times"
echo "正在构建 $variant 安装包，发布时间 $PUBLISHED_AT_ISO"
QIFEI_BUILD_TIME_MS="$BUILD_TIME_MS" ./gradlew "$assemble" "${flags[@]}"

mkdir -p dist
work=$(mktemp -d dist/.release.XXXXXXXX)
trap 'rm -rf "$work"' EXIT
cp "app/build/outputs/apk/$variant/app-$variant.apk" "$work/$filename"
if command -v apksigner >/dev/null; then
  apksigner verify --verbose "$work/$filename" || die "安装包签名校验失败"
else
  echo "警告：未找到 apksigner，未校验签名" >&2
fi
if command -v aapt2 >/dev/null; then
  permissions=$(aapt2 dump permissions "$work/$filename")
  forbidden='BIND_ACCESSIBILITY_SERVICE|BIND_NOTIFICATION_LISTENER_SERVICE|READ_EXTERNAL_STORAGE|READ_MEDIA_IMAGES|QUERY_ALL_PACKAGES'
  if grep -E "$forbidden" <<< "$permissions" >&2; then die "安装包包含禁止权限"; fi
else
  echo "警告：未找到 aapt2，未校验权限" >&2
fi
if command -v shasum >/dev/null; then
  digest=$(shasum -a 256 "$work/$filename")
else
  digest=$(sha256sum "$work/$filename")
fi
sha=${digest%% *}
printf '%s' "$notes" | python3 -c '
import json, sys
code, name, tag, published, url, digest = sys.argv[1:]
json.dump(dict(versionCode=int(code), versionName=name, tag=tag, publishedAt=published,
               notes=sys.stdin.read(), apkUrl=url, sha256=digest), sys.stdout, ensure_ascii=False, indent=2)
print()
' "$code" "$version" "$tag" "$PUBLISHED_AT_ISO" "$apk_url" "$sha" > "$work/latest.json"
mv "$work/$filename" "$DIST_APK"
mv "$work/latest.json" dist/latest.json

if (( sync_aws )); then
  python3 - "$aws_url" > "$work/latest.json" <<'PY'
import json, sys
from pathlib import Path
feed = json.loads(Path('dist/latest.json').read_text(encoding='utf-8'))
feed['apkUrl'] = sys.argv[1]
print(json.dumps(feed, ensure_ascii=False, indent=2))
PY
  # 在同一文件系统暂存。安装包就位后才切换客户端读取的清单。
  remote_work="$aws_dir/${work##*/}"
  ssh "$aws_host" "mkdir -p '$aws_dir' && mkdir '$remote_work'"
  scp "$DIST_APK" "$work/latest.json" "$aws_host:$remote_work/"
  ssh "$aws_host" sh -s -- "$remote_work" "$filename" "$sha" <<'REMOTE'
set -eu
cd "$1"
printf '%s  %s\n' "$3" "$2" | sha256sum -c -
if [ -f ../latest.json ]; then
  cp -p ../latest.json latest.json.bak
  mv -f latest.json.bak ../latest.json.bak
fi
mv -f "$2" "../$2"
mv -f latest.json ../latest.json
cd ..
rmdir "$1"
REMOTE
  echo "AWS 更新地址 $aws_url"
fi

if (( !skip_publish )); then
  commit=$(git rev-parse HEAD)
  git push origin HEAD
  if (( existing )); then
    gh release upload "$tag" "$DIST_APK" --repo "$repo" --clobber
    printf '%s' "$notes" | gh release edit "$tag" --repo "$repo" --title "$title" --notes-file -
  else
    printf '%s' "$notes" | gh release create "$tag" "$DIST_APK" --repo "$repo" --target "$commit" --title "$title" --notes-file -
  fi
  echo "GitHub Release：$repo_url/releases/tag/$tag"
else
  echo "本地构建完成，已跳过 GitHub 发布"
fi
printf '版本 %s（构建号 %s）\n发布时间 %s\n安装包 %s（%s 字节）\nSHA-256 %s\n更新文件 dist/latest.json\n' \
  "$tag" "$code" "$PUBLISHED_AT_ISO" "$DIST_APK" "$(wc -c < "$DIST_APK" | tr -d ' ')" "$sha"
