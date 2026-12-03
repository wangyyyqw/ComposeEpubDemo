#!/bin/sh
set -eu

project_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
wrapper_dir="$project_dir/gradle/wrapper"
wrapper_jar="$wrapper_dir/gradle-wrapper.jar"
wrapper_sha=7d3a4ac4de1c32b59bc6a4eb8ecb8e612ccd0cf1ae1e99f66902da64df296172

if [ ! -f "$wrapper_jar" ]; then
    temp_jar=$(mktemp "$wrapper_dir/wrapper.XXXXXX")
    trap 'rm -f "$temp_jar"' EXIT
    distro_dir="${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/gradle-8.14-bin"
    for archive in "$distro_dir"/*/gradle-8.14/lib/plugins/gradle-wrapper-main-8.14.jar; do
        if [ -f "$archive" ] && unzip -p "$archive" gradle-wrapper.jar > "$temp_jar"; then
            break
        fi
    done
    if [ ! -s "$temp_jar" ]; then
        curl --fail --silent --show-error --location --max-time 30 \
            'https://raw.githubusercontent.com/gradle/gradle/v8.14.0/gradle/wrapper/gradle-wrapper.jar' \
            --output "$temp_jar"
    fi
    if command -v sha256sum >/dev/null 2>&1; then
        fingerprint=$(sha256sum "$temp_jar")
    else
        fingerprint=$(shasum -a 256 "$temp_jar")
    fi
    if [ "${fingerprint%% *}" != "$wrapper_sha" ]; then
        printf '%s\n' 'Gradle Wrapper 校验失败。' >&2
        exit 1
    fi
    mv -f "$temp_jar" "$wrapper_jar"
    trap - EXIT
fi

java_cmd=java
if [ -n "${JAVA_HOME:-}" ]; then
    java_cmd="$JAVA_HOME/bin/java"
fi
exec "$java_cmd" -classpath "$wrapper_jar" org.gradle.wrapper.GradleWrapperMain "$@"
