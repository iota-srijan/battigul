#!/bin/sh
# Unpacks Redis from Ubuntu's own package archive into ~/.battigul/redis. Needs no root.
# The normal way is simpler if you know your WSL password: sudo apt install redis-server
set -e
DIR="$HOME/.battigul/redis"
mkdir -p "$DIR/debs"
cd "$DIR/debs"
apt-get download redis-server redis-tools liblzf1
for deb in *.deb; do dpkg -x "$deb" ..; done
cat > "$DIR/run.sh" <<'RUN'
#!/bin/sh
D="$HOME/.battigul/redis"
LD_LIBRARY_PATH="$(dirname "$(find "$D/usr/lib" -name 'liblzf.so.1' | head -1)")" exec "$D/usr/bin/redis-server" "$@"
RUN
chmod +x "$DIR/run.sh"
"$DIR/run.sh" --version
