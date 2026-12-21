set shell := ["bash", "-euo", "pipefail", "-c"]
set working-directory := "server"

just := quote(just_executable()) + " --justfile " + quote(justfile())

default:
    @{{ just }} --list --unsorted

install:
    @pnpm install
    @pnpm types

dev: (migrate "local")
    @pnpm exec wrangler dev

test:
    @pnpm test

typecheck:
    @pnpm typecheck

android-test:
    @cd ../android && ./gradlew :bareed:testDebugUnitTest

android-sample:
    @cd ../android && ./gradlew :sample:assembleDebug

migrate where="local" config="":
    @{{ just }} _wrangler {{ quote(where) }} {{ quote(config) }} d1 migrations apply DB --force

crashes package="" where="local" config="":
    #!/usr/bin/env bash
    set -euo pipefail
    package={{ quote(package) }}
    filter=""
    if [ -n "$package" ]; then
      filter="WHERE package = '${package//\'/\'\'}'"
    fi
    {{ just }} _wrangler {{ quote(where) }} {{ quote(config) }} d1 execute DB --json --command \
      "SELECT package, exception, root_cause, count, last_seen, last_version_name, last_version_code FROM crashes $filter ORDER BY count DESC, last_seen DESC"

report id where="local" config="":
    #!/usr/bin/env bash
    set -euo pipefail
    id={{ quote(id) }}
    if [[ ! "$id" =~ ^[0-9]+$ ]]; then
      echo "id must be a number" >&2
      exit 2
    fi
    {{ just }} _wrangler {{ quote(where) }} {{ quote(config) }} d1 execute DB --json --command \
      "SELECT * FROM reports WHERE id = $id"

export from to where="local" config="":
    #!/usr/bin/env bash
    set -euo pipefail
    from={{ quote(from) }}
    to={{ quote(to) }}
    date='^[0-9]{4}-[0-9]{2}-[0-9]{2}$'
    if [[ ! "$from" =~ $date || ! "$to" =~ $date ]]; then
      echo "from and to must be dates like 2026-12-31" >&2
      exit 2
    fi
    {{ just }} _wrangler {{ quote(where) }} {{ quote(config) }} d1 execute DB --json --command \
      "SELECT * FROM reports WHERE received_at >= '${from}T00:00:00.000Z' AND received_at <= '${to}T23:59:59.999Z' ORDER BY received_at"

deploy name:
    @{{ just }} migrate remote {{ quote(name) }}
    @{{ just }} _wrangler remote {{ quote(name) }} deploy

[private]
[positional-arguments]
_wrangler where config +args:
    #!/usr/bin/env bash
    set -euo pipefail
    where=$1
    config=$2
    shift 2
    case "$where" in
      local|remote) ;;
      *) echo "where must be local or remote" >&2; exit 2 ;;
    esac
    config_args=()
    if [ -n "$config" ]; then
      if [[ ! "$config" =~ ^[A-Za-z0-9._-]+$ ]]; then
        echo "config must be a name from deploy/, like myapp" >&2
        exit 2
      fi
      if [ ! -f "deploy/$config.jsonc" ]; then
        echo "missing deploy/$config.jsonc" >&2
        exit 1
      fi
      config_args=(--config "deploy/$config.jsonc")
    fi
    if [ "$1" = "deploy" ]; then
      pnpm exec wrangler "$@" "${config_args[@]}"
    else
      pnpm exec wrangler "$@" --"$where" "${config_args[@]}"
    fi
