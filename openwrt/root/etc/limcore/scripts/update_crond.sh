#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
#
# Cron job of automatic subscription updates (root's crontab, #limcore_autosetup).
# Rule-sets are refreshed by the core itself.

SCRIPTS_DIR="${LIMCORE_SCRIPTS_DIR:-/etc/limcore/scripts}"
exec "$SCRIPTS_DIR/update_subscriptions.uc"
