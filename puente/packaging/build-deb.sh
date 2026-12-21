#!/usr/bin/env bash
# Crea yotuve-puente_<versión>_all.deb (Python 3 ya viene en Debian/Ubuntu: no lleva nada más).
# Uso (desde la raíz del repositorio): puente/packaging/build-deb.sh 1.250
set -euo pipefail
VERSION="$1"
OUT="yotuve-puente_${VERSION}_all.deb"
ROOT="$(mktemp -d)"
trap 'rm -rf "$ROOT"' EXIT

mkdir -p "$ROOT/usr/lib/yotuve-puente" "$ROOT/usr/share/doc/yotuve-puente" "$ROOT/lib/systemd/system" "$ROOT/etc/default" "$ROOT/DEBIAN"
install -m 755 puente/puente.py "$ROOT/usr/lib/yotuve-puente/puente.py"
install -m 644 puente/packaging/apache-yotuve-puente.conf puente/packaging/nginx-yotuve-puente.conf puente/README.md "$ROOT/usr/share/doc/yotuve-puente/"
install -m 644 puente/packaging/yotuve-puente.service "$ROOT/lib/systemd/system/yotuve-puente.service"
install -m 644 puente/packaging/yotuve-puente.default "$ROOT/etc/default/yotuve-puente"
install -m 755 puente/packaging/postinst "$ROOT/DEBIAN/postinst"
install -m 755 puente/packaging/prerm "$ROOT/DEBIAN/prerm"
install -m 755 puente/packaging/postrm "$ROOT/DEBIAN/postrm"
echo "/etc/default/yotuve-puente" > "$ROOT/DEBIAN/conffiles"
SIZE="$(du -sk "$ROOT/usr" | cut -f1)"
cat > "$ROOT/DEBIAN/control" <<CTRL
Package: yotuve-puente
Version: ${VERSION}
Architecture: all
Maintainer: yotuve <https://github.com/kosecanet/Yotuve>
Installed-Size: ${SIZE}
Depends: systemd, python3 (>= 3.8)
Section: net
Priority: optional
Homepage: https://github.com/kosecanet/Yotuve
Description: Puente de yotuve entre la pantalla web y el móvil
 Une la pantalla web de yotuve (tele, ordenador, tablet) con la app del
 móvil y reenvía los mensajes. No guarda nada en disco ni escribe registros.
CTRL
dpkg-deb --root-owner-group -Zxz --build "$ROOT" "$OUT" >/dev/null
echo "$OUT"
