#!/bin/sh
# Refreshes apt's package lists from Ubuntu's archive only. Hosted Ubuntu runners also list
# Microsoft's package repository, which CI installs nothing from; when it answers 403 (it did on
# 2026-12-13), `apt-get update` exits 100 and the job fails before any test runs.
set -eu
grep -l 'packages\.microsoft\.com' /etc/apt/sources.list.d/* 2>/dev/null | xargs -r sudo rm -f --
sudo apt-get update
