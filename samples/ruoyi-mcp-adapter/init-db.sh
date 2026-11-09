#!/bin/sh
set -eu
export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --protocol=socket --user=root --default-character-set=utf8mb4 "$MYSQL_DATABASE" < /sample/ry_vue.sql
mysql --protocol=socket --user=root --default-character-set=utf8mb4 "$MYSQL_DATABASE" < /sample/ry_workflow.sql
