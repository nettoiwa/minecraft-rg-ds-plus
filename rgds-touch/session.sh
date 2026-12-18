# Sourced by the vanilla launch script after PortMaster selects the controller.
# SPDX-License-Identifier: MIT

rgds_stop_touch() {
    local status=$?
    if [[ -n "${rgds_touch_pid:-}" ]]; then
        if $ESUDO kill -TERM "$rgds_touch_pid" 2>/dev/null; then
            wait "$rgds_touch_pid" 2>/dev/null || true
        fi
        rgds_touch_pid=
    fi
    return "$status"
}

rgds_start_touch() {
    local binary="$GAMEDIR/rgds-touch/rgds-touch"
    local touch_log="$GAMEDIR/rgds-touch.log"
    local config="$CONFDIR/rgds-touch.conf"
    local gain_x=100 gain_y=100 swap=0 key value
    if [[ -r "$config" ]]; then
        while IFS='=' read -r key value || [[ -n "$key" ]]; do
            case "$key" in
                gain_x) gain_x=$value ;;
                gain_y) gain_y=$value ;;
                swap_axes) swap=$value ;;
            esac
        done < "$config"
    fi

    if [[ ! -x "$binary" ]]; then
        $ESUDO chmod +x "$binary" || {
            printf '%s\n' 'rgds-touch: cannot make the helper executable'
            return
        }
    fi

    # Keep D-pad cursor movement available even if uinput or Goodix is unavailable.
    gptk_filename="rgds-touch/rgds-plus.gptk"
    trap rgds_stop_touch EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    printf 'rgds-touch: gain X=%s%% Y=%s%% swap=%s\n' "$gain_x" "$gain_y" "$swap"
    $ESUDO "$binary" "$$" "$gain_x" "$gain_y" "$swap" >"$touch_log" 2>&1 &
    rgds_touch_pid=$!
    printf 'rgds-touch: helper PID %s, see %s\n' "$rgds_touch_pid" "$touch_log"
}
