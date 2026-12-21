#!/bin/sh
set -eu
# Existing snap.certbot.renew.timer performs renewal; reload only a valid config.
/usr/sbin/nginx -t
/bin/systemctl reload nginx
