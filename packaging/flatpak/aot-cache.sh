# The JVM's ahead-of-time cache for the Linux launchers. The AppImage's AppRun and the Flatpak
# bundle's and Flathub's vivenotes source this file and call vive_aot_prepare before starting Java.
#
# The cache (JDK 25) holds the classes a launch uses already read, verified and linked, which
# brings the page up about a second sooner. Nothing of it ships: the first launch of a build
# records what the app loads, and when that session ends the JVM writes the cache to the user's
# cache folder (about 100 MB, a few seconds after the window has closed). Later launches of the
# same build map it. VIVENOTES_AOT_CACHE=0 turns it off; deleting the folder starts over.
#
# The folder, $XDG_CACHE_HOME/vivenotes/aot (inside Flatpak the app's own cache folder), holds:
#   KEY.aot           the cache of build KEY: only the running build's is kept
#   KEY.XXXXXX/       a recording: the recording app holds its lock until it has ended, and the JVM
#                     removes app.aot.config only once app.aot is complete
#   KEY.try1 to 3     recordings started for KEY before it had a cache: never more than three
#   .lock             held while a launcher tidies the folder
# Every step is optional: when one fails the app starts without a cache, as it would anyway.

vive_aot_flag=
vive_aot_verify=

# Reads the build's key from [key file] and sets vive_aot_flag and vive_aot_verify: each one java
# option or empty. Call it with `|| :` so that nothing here stops the launcher.
vive_aot_prepare() {
    vive_aot_flag=
    vive_aot_verify=
    vive_aot_key=
    IFS= read -r vive_aot_key < "$1" || :
    # The key names files: hexadecimal only.
    case $vive_aot_key in '' | *[!0-9a-f]*) return 0 ;; esac
    [ "${VIVENOTES_AOT_CACHE-}" != 0 ] || return 0
    # The XDG specification ignores a relative path, as the app does.
    case ${XDG_CACHE_HOME-} in
        /*) vive_aot_dir=$XDG_CACHE_HOME/vivenotes/aot ;;
        *) case ${HOME-} in /*) vive_aot_dir=$HOME/.cache/vivenotes/aot ;; *) return 0 ;; esac ;;
    esac
    vive_aot_cache=$vive_aot_dir/$vive_aot_key.aot
    if [ -s "$vive_aot_cache" ] && ! vive_aot_untidy; then
        vive_aot_use
        return 0
    fi
    if ! command -v flock > /dev/null 2>&1 || ! mkdir -p "$vive_aot_dir" 2> /dev/null; then
        [ ! -s "$vive_aot_cache" ] || vive_aot_use
        return 0
    fi
    command exec 8>> "$vive_aot_dir/.lock" || return 0
    if flock -w 5 8; then
        vive_aot_tidy
        if [ -s "$vive_aot_cache" ]; then
            vive_aot_use
        elif [ -z "$vive_aot_recording" ]; then
            vive_aot_record
        fi
    fi
    exec 8>&-
}

vive_aot_use() {
    vive_aot_flag=-XX:AOTCache=$vive_aot_cache
    # Checks the cache's checksums (about 15 ms): a damaged file is then skipped instead of crashing
    # the JVM at every launch.
    vive_aot_verify=-XX:+VerifySharedSpaces
}

# True when the folder holds anything besides this build's cache.
vive_aot_untidy() {
    for vive_aot_entry in "$vive_aot_dir"/*; do
        if [ "$vive_aot_entry" != "$vive_aot_cache" ] && { [ -e "$vive_aot_entry" ] || [ -L "$vive_aot_entry" ]; }; then
            return 0
        fi
    done
    return 1
}

# Under the folder's lock: keeps the cache of a recording of this build that has finished, and
# removes every recording that has ended and whatever belongs to other builds. Recordings whose
# app still runs stay; vive_aot_recording tells whether one of them is this build's.
vive_aot_tidy() {
    vive_aot_recording=
    for vive_aot_entry in "$vive_aot_dir"/*; do
        [ -d "$vive_aot_entry" ] && [ ! -L "$vive_aot_entry" ] || continue
        if ! flock -n "$vive_aot_entry/lock" true 2> /dev/null; then
            case ${vive_aot_entry##*/} in "$vive_aot_key".*) vive_aot_recording=1 ;; esac
            continue
        fi
        case ${vive_aot_entry##*/} in
            "$vive_aot_key".*)
                if [ ! -s "$vive_aot_cache" ] && [ -s "$vive_aot_entry/app.aot" ] &&
                    [ ! -e "$vive_aot_entry/app.aot.config" ]; then
                    mv -f "$vive_aot_entry/app.aot" "$vive_aot_cache" || :
                fi ;;
        esac
        rm -rf "$vive_aot_entry" || :
    done
    for vive_aot_entry in "$vive_aot_dir"/*; do
        { [ -e "$vive_aot_entry" ] || [ -L "$vive_aot_entry" ]; } || continue
        case ${vive_aot_entry##*/} in
            "$vive_aot_key".aot) ;;
            "$vive_aot_key".try[123]) [ ! -s "$vive_aot_cache" ] || rm -f "$vive_aot_entry" || : ;;
            *) [ -d "$vive_aot_entry" ] && [ ! -L "$vive_aot_entry" ] || rm -rf "$vive_aot_entry" || : ;;
        esac
    done
}

# Under the folder's lock: has this launch record the cache, unless three recordings of this build
# have already ended without one (a full disk, or a session that is always cut short).
vive_aot_record() {
    if [ -e "$vive_aot_dir/$vive_aot_key.try3" ]; then
        return 0
    elif [ -e "$vive_aot_dir/$vive_aot_key.try2" ]; then
        vive_aot_try=3
    elif [ -e "$vive_aot_dir/$vive_aot_key.try1" ]; then
        vive_aot_try=2
    else
        vive_aot_try=1
    fi
    printf '' > "$vive_aot_dir/$vive_aot_key.try$vive_aot_try" || return 0
    vive_aot_new=$(mktemp -d "$vive_aot_dir/$vive_aot_key.XXXXXX" 2> /dev/null) || return 0
    # The app inherits descriptor 9, so the lock lasts as long as the app and the JVM's child that
    # writes the cache at exit.
    if command exec 9> "$vive_aot_new/lock" && flock -n 9; then
        vive_aot_flag=-XX:AOTCacheOutput=$vive_aot_new/app.aot
    else
        exec 9>&-
        rm -rf "$vive_aot_new" || :
    fi
}
