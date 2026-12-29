# fetch <name>...: the sources of parts.txt that are named, at exactly their commit, into $S. (Sourced.)
fetch() {
    local name address commit
    while read -r name address commit; do
        [[ -n $name && $name != \#* && " $* " == *" $name "* && ! -e $S/$name/.git/whole ]] || continue
        echo "=== $name"
        rm -rf "${S:?}/$name"; git init -q "$S/$name"
        git -C "$S/$name" fetch -q --depth 1 "$address" "$commit"; git -C "$S/$name" checkout -qf FETCH_HEAD
        # (Of the others only their tests need theirs.)
        [ "$name" != libplacebo ] || git -C "$S/$name" submodule --quiet update --init --depth 1
        touch "$S/$name/.git/whole"
    done < "$HERE/parts.txt"
}
