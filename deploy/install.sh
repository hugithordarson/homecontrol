#!/bin/bash
# One-time server setup for HomeControl's WO deployment stack on hubuntu.
# Everything is staged in ~hugi/wo-stage by deploy-time tooling; this script
# just needs root to place it and register the systemd services.
#
# Run as: sudo bash /home/hugi/wo-stage/install.sh <wotaskd password hash> <Let's Encrypt email>
#
# The hash (as JavaMonitor stores it in SiteConfig) is kept out of the repo:
# SiteConfig.xml and modulo.toml carry the placeholder WOTASKD_PASSWORD_HASH.
# modulo.toml's admin password is generated here, and it ends up only on the server.
set -euo pipefail

STAGE=/home/hugi/wo-stage
PASSWORD_HASH="${1:?Usage: install.sh <wotaskd password hash> <Let's Encrypt email>}"
ACME_EMAIL="${2:?Usage: install.sh <wotaskd password hash> <Let's Encrypt email>}"

# Bundles are built for /opt/jdk-26 (hz1 convention); point it at the JDK we have
[ -e /opt/jdk-26 ] || ln -s /opt/jdk-26.0.2 /opt/jdk-26

mkdir -p /opt/webobjects/apps /opt/webobjects/conf /opt/webobjects/log /opt/webobjects/sites /opt/webobjects/acme /opt/webobjects/tls

cp -r "$STAGE/apps/." /opt/webobjects/apps/
sed "s/WOTASKD_PASSWORD_HASH/$PASSWORD_HASH/" "$STAGE/conf/SiteConfig.xml" > /opt/webobjects/conf/SiteConfig.xml

# modulo's front-end: the main config, one sites file per app, and a self-signed certificate for the
# LAN names (Let's Encrypt can't validate a private address; the public name gets a real one automatically)
sed -e "s/WOTASKD_PASSWORD_HASH/$PASSWORD_HASH/" -e "s/ACME_EMAIL/$ACME_EMAIL/" -e "s/ADMIN_PASSWORD/$(openssl rand -hex 16)/" "$STAGE/conf/modulo.toml" > /opt/webobjects/modulo.toml
chmod 600 /opt/webobjects/modulo.toml
cp "$STAGE"/sites/*.toml /opt/webobjects/sites/
[ -e /opt/webobjects/tls/lan-cert.pem ] || openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/CN=ljos.rebbi.is" \
	-addext "subjectAltName=DNS:ljos.rebbi.is,IP:10.0.1.40" \
	-keyout /opt/webobjects/tls/lan-key.pem -out /opt/webobjects/tls/lan-cert.pem
chmod 700 /opt/webobjects/acme /opt/webobjects/tls
chown -R hugi:hugi /opt/webobjects

for unit in "$STAGE"/units/*.service; do
	sed "s/WOTASKD_PASSWORD_HASH/$PASSWORD_HASH/" "$unit" > "/etc/systemd/system/$(basename "$unit")"
done
systemctl daemon-reload
systemctl enable --now wotaskd javamonitor modulo

echo "== services:"
systemctl --no-pager --plain --lines=0 status wotaskd javamonitor modulo | grep -E "\.service|Active:"
