#!/usr/bin/env bash
set -eu

repo_root=$(git rev-parse --show-toplevel)
cd "$repo_root"

staged_files=()
while IFS= read -r -d '' file; do
    case "$file" in
        src/main/java/* | src/test/java/* | */src/main/java/* | */src/test/java/*)
            staged_files+=("$file")
            ;;
    esac
done < <(git diff --cached --name-only -z --diff-filter=ACMR -- '*.java')
[ "${#staged_files[@]}" -gt 0 ] || exit 0

temp_root=$(mktemp -d)
index_root="$temp_root/index"
working_root="$temp_root/working"
staged_root="$temp_root/staged"
working_format_root="$temp_root/working-format"
merged_root="$temp_root/merged"
mkdir -p "$index_root" "$working_root" "$staged_root" "$merged_root"

git_index=$(git rev-parse --git-path index)
case "$git_index" in
    /* | ?:/*) ;;
    *) git_index="$repo_root/$git_index" ;;
esac
index_backup="$temp_root/git-index.backup"
cp -- "$git_index" "$index_backup"

restore_needed=0
cleanup() {
    status=$?
    trap - EXIT HUP INT TERM
    set +e
    if [ "$restore_needed" -eq 1 ]; then
        cp -- "$index_backup" "$git_index"
        for restore_file in "${staged_files[@]}"; do
            cp -- "$working_root/$restore_file" "$repo_root/$restore_file"
        done
    fi
    rm -rf -- "$temp_root"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

# 在独立目录中导出 Git index，确保格式化器只看到本次准备提交的版本。
git checkout-index --all --prefix="$index_root/"

original_index_entries=()
has_partial_stage=0
for file in "${staged_files[@]}"; do
    if [ ! -f "$file" ]; then
        echo "提交已中止：工作区中的 Java 文件不存在：$file" >&2
        exit 1
    fi
    mkdir -p "$working_root/$(dirname "$file")" "$staged_root/$(dirname "$file")" \
        "$merged_root/$(dirname "$file")"
    cp -- "$file" "$working_root/$file"
    cp -- "$index_root/$file" "$staged_root/$file"
    if ! cmp -s -- "$working_root/$file" "$staged_root/$file"; then
        has_partial_stage=1
    fi

    entry=$(git ls-files --stage -- "$file")
    metadata=${entry%%$'\t'*}
    stage=${metadata##* }
    if [ -z "$metadata" ] || [ "$stage" != "0" ]; then
        echo "提交已中止：无法读取 Java 文件的 Git index 条目：$file" >&2
        exit 1
    fi
    original_index_entries+=("$metadata")
done

if [ "$has_partial_stage" -eq 1 ]; then
    mkdir -p "$working_format_root"
    git checkout-index --all --prefix="$working_format_root/"
    for file in "${staged_files[@]}"; do
        cp -- "$working_root/$file" "$working_format_root/$file"
    done
fi

classify_file() {
    local target_file=$1
    case "$target_file" in
        src/main/java/*)
            module=.
            scope=main
            include=${target_file#src/main/java/}
            ;;
        src/test/java/*)
            module=.
            scope=test
            include=${target_file#src/test/java/}
            ;;
        */src/main/java/*)
            module=${target_file%%/src/main/java/*}
            scope=main
            include=${target_file#"$module/src/main/java/"}
            ;;
        */src/test/java/*)
            module=${target_file%%/src/test/java/*}
            scope=test
            include=${target_file#"$module/src/test/java/"}
            ;;
        *)
            echo "提交已中止：无法识别 Java 文件所属的 Maven 源码目录：$target_file" >&2
            exit 1
            ;;
    esac
}

group_modules=()
group_scopes=()
for file in "${staged_files[@]}"; do
    classify_file "$file"
    case "$include" in
        *,*)
            echo "提交已中止：Java 相对路径包含逗号，Spring Java Format 无法安全处理：$include" >&2
            exit 1
            ;;
    esac

    group_index=-1
    for ((index = 0; index < ${#group_modules[@]}; index++)); do
        if [[ ${group_modules[index]} == "$module" && ${group_scopes[index]} == "$scope" ]]; then
            group_index=$index
            break
        fi
    done
    if [ "$group_index" -lt 0 ]; then
        group_index=${#group_modules[@]}
        group_modules+=("$module")
        group_scopes+=("$scope")
    fi
done

format_groups() {
    format_root=$1
    format_label=$2
    for ((group_index = 0; group_index < ${#group_modules[@]}; group_index++)); do
        target_module=${group_modules[group_index]}
        target_scope=${group_scopes[group_index]}
        includes=
        for file in "${staged_files[@]}"; do
            classify_file "$file"
            if [[ $module == "$target_module" && $scope == "$target_scope" ]]; then
                if [ -n "$includes" ]; then
                    includes="$includes,$include"
                else
                    includes=$include
                fi
            fi
        done
        module=$target_module
        scope=$target_scope

        if [ "$module" = "." ]; then
            pom=pom.xml
        else
            pom="$module/pom.xml"
        fi

        echo "正在格式化${format_label}中的 Java 文件：$module ($scope)"
        if ! (cd "$format_root" && mvn -q -f "$pom" -DskipTests "-Dspring-javaformat.includes=$includes" \
            "io.spring.javaformat:spring-javaformat-maven-plugin:apply@format-staged-$scope"); then
            return 1
        fi
    done
}

if ! format_groups "$index_root" " Git index "; then
    echo "提交已中止：Maven Java 格式化失败。" >&2
    exit 1
fi

working_format_succeeded=0
if [ "$has_partial_stage" -eq 1 ]; then
    if format_groups "$working_format_root" "包含未提交改动的工作区版本"; then
        working_format_succeeded=1
    else
        echo "工作区版本暂时无法独立格式化，将尝试只合并 Git index 的格式变化。" >&2
    fi
fi

formatted_blobs=()
file_modes=()
for ((file_index = 0; file_index < ${#staged_files[@]}; file_index++)); do
    file=${staged_files[file_index]}
    staged_file="$staged_root/$file"
    formatted_file="$index_root/$file"
    working_file="$working_root/$file"
    merged_file="$merged_root/$file"

    if [ "$has_partial_stage" -eq 0 ] || cmp -s -- "$working_file" "$staged_file"; then
        cp -- "$formatted_file" "$merged_file"
    elif [ "$working_format_succeeded" -eq 1 ]; then
        cp -- "$working_format_root/$file" "$merged_file"
    elif cmp -s -- "$staged_file" "$formatted_file"; then
        cp -- "$working_file" "$merged_file"
    elif ! git merge-file -p "$working_file" "$staged_file" "$formatted_file" >"$merged_file"; then
        echo "提交已中止：格式化结果无法与未暂存修改安全合并：$file" >&2
        echo "工作区和 Git index 均未修改。请先在 IDEA 中格式化该文件，或调整 ChangeList 后重试。" >&2
        exit 1
    fi

    metadata=${original_index_entries[file_index]}
    file_modes+=("${metadata%% *}")
    formatted_blobs+=("$(git hash-object -w -- "$index_root/$file")")
done

# Maven 执行期间若 IDEA 或其他进程又修改了文件或 index，则放弃本次更新，避免覆盖并发改动。
for ((file_index = 0; file_index < ${#staged_files[@]}; file_index++)); do
    file=${staged_files[file_index]}
    if ! cmp -s -- "$file" "$working_root/$file"; then
        echo "提交已中止：格式化期间工作区文件发生变化：$file" >&2
        exit 1
    fi
    current_entry=$(git ls-files --stage -- "$file")
    current_metadata=${current_entry%%$'\t'*}
    if [ "$current_metadata" != "${original_index_entries[file_index]}" ]; then
        echo "提交已中止：格式化期间 Git index 发生变化：$file" >&2
        exit 1
    fi
done

restore_needed=1
for ((file_index = 0; file_index < ${#staged_files[@]}; file_index++)); do
    file=${staged_files[file_index]}
    cp -- "$merged_root/$file" "$file"
    git update-index --cacheinfo "${file_modes[file_index]}" "${formatted_blobs[file_index]}" "$file"
done
restore_needed=0
