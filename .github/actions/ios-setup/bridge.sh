#!/bin/bash
# The Rust bridge as a static library for iOS, built in the background.
#   bridge.sh start <target> <profile>
#   bridge.sh wait  <target> <profile>   until it is there; fails when it could not be built
set -euo pipefail
cd "$(dirname "$0")/../../../rust"
TARGET=$2 PROFILE=$3
LOG=$RUNNER_TEMP/bridge-$TARGET.log
END=$RUNNER_TEMP/bridge-$TARGET.end
case $1 in
    start)
        rustup target add "$TARGET"
        (
            code=0
            cargo rustc --locked -p bridge --lib --profile "$PROFILE" --target "$TARGET" --crate-type staticlib \
                -- --print native-static-libs || code=$?
            echo "$code" > "$END.new" && mv "$END.new" "$END"
        ) > "$LOG" 2>&1 < /dev/null &
        ;;
    wait)
        if [ -e "$LOG" ]; then
            until [ -e "$END" ]; do sleep 1; done
            cat "$LOG"
            [ "$(cat "$END")" = 0 ]
        fi
        ls -la "target/$TARGET/$PROFILE/libstremio_bridge.a"
        ;;
esac
