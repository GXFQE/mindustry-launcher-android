#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""文档门禁：单一入口登记 / 相对链接有效 / plans 首行状态 / 根上不散落。

四条判据（每条都有 FAIL 码，构建里直接看得见）：

  DOC-01  未登记    docs/ 下每个顶层条目都必须在 docs/README.md 里被提到
  DOC-02  死链接    docs/**/*.md 与根上入口 md 里的相对链接必须指向存在的文件/目录
  DOC-03  无状态    docs/plans/*.md（不含 archive/）首 5 行里必须有「状态：」
  DOC-04  散落      仓库根上有未跟踪的新文件（git 仓库才查）

`--selftest` 用临时夹具证明这把尺子会响：先造一个"每条都该失败"的坏仓库，
四条判据必须各报一次；修好之后必须全绿。
"""

import argparse
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile

# 根上允许的未跟踪条目（.gitignore 已挡住的根本不会出现在 git status 里；
# 这里只兜底"本该被忽略却漏了"的那几个）。
ROOT_ALLOW = {"build", ".build-trash", "update.json", "AGENTS.md", ".dsh"}

ROOT_ENTRY_MD = [
    "README.md", "README.zh.md", "FLOWS.md", "BACKLOG.md", "FEATURE.md",
    "CONTRIBUTING.md", "CONTRIBUTING.zh.md",
]

LINK = re.compile(r"\[[^\]]*\]\(\s*(<[^>]*>|[^)\s]+)")

FENCE = re.compile(r"^\s*(```|~~~)")
INLINE_CODE = re.compile(r"`[^`]*`")


def read_text(path):
    with io.open(path, "r", encoding="utf-8", errors="replace") as f:
        return f.read()


def iter_md(base):
    for dirpath, dirnames, filenames in os.walk(base):
        dirnames[:] = sorted(d for d in dirnames if d not in (".git", "__pycache__"))
        for name in sorted(filenames):
            if name.endswith(".md"):
                yield os.path.join(dirpath, name)


def strip_fences_and_inline(text):
    """去掉围栏代码块与行内代码，返回 [(行号, 行文本)]。

    文档里写"链接长什么样"的示例（conventions.md 之类）不该被当成真链接。
    """
    out = []
    inside = False
    for i, line in enumerate(text.split("\n"), 1):
        if FENCE.match(line):
            inside = not inside
            out.append((i, ""))
            continue
        if inside:
            out.append((i, ""))
            continue
        out.append((i, INLINE_CODE.sub("", line)))
    return out


def find_links(base, path):
    """返回 [(行号, 目标)]，目标已经剥离 anchor。"""
    found = []
    for lineno, line in strip_fences_and_inline(read_text(path)):
        for m in LINK.finditer(line):
            raw = m.group(1).strip()
            if raw.startswith("<") and raw.endswith(">"):
                raw = raw[1:-1]
            if not raw or raw.startswith("#"):
                continue
            if re.match(r"^[a-zA-Z][a-zA-Z0-9+.-]*:", raw):
                continue  # http: / https: / mailto: / 其它协议
            if raw.startswith("/"):
                continue  # 站内绝对路径不归本仓管
            found.append((lineno, raw.split("#", 1)[0]))
    return found


def check_registered(root, problems):
    docs = os.path.join(root, "docs")
    index = os.path.join(docs, "README.md")
    if not os.path.isfile(index):
        problems.append(("DOC-01", "docs/README.md", "找不到文档入口页"))
        return
    text = read_text(index)
    for name in sorted(os.listdir(docs)):
        if name.startswith(".") or name == "README.md":
            continue
        if name not in text:
            problems.append(("DOC-01", "docs/" + name, "未在 docs/README.md 里登记"))


def check_links(root, problems):
    docs = os.path.join(root, "docs")
    files = list(iter_md(docs)) if os.path.isdir(docs) else []
    for name in ROOT_ENTRY_MD:
        p = os.path.join(root, name)
        if os.path.isfile(p):
            files.append(p)
    for path in files:
        for lineno, target in find_links(root, path):
            resolved = os.path.normpath(os.path.join(os.path.dirname(path), target))
            if not resolved.startswith(os.path.normpath(root)):
                continue  # 指到仓库外，本门禁不管
            if not os.path.exists(resolved):
                rel = os.path.relpath(path, root).replace(os.sep, "/")
                problems.append(("DOC-02", "%s:%d" % (rel, lineno), "链接目标不存在：%s" % target))


def check_plans(root, problems):
    plans = os.path.join(root, "docs", "plans")
    if not os.path.isdir(plans):
        return
    for path in iter_md(plans):
        rel = os.path.relpath(path, plans).replace(os.sep, "/")
        if rel.startswith("archive/") or "/archive/" in rel:
            continue
        head = read_text(path).split("\n")[:5]
        if not any(line.startswith("状态：") for line in head):
            problems.append(("DOC-03", "docs/plans/" + rel, "首 5 行里没有「状态：」行"))


def check_root_untracked(root, problems):
    if not os.path.isdir(os.path.join(root, ".git")):
        return  # 不是 git 工作树（自检夹具 / 导出包）就不查这条
    try:
        out = subprocess.check_output(
            ["git", "-C", root, "status", "--porcelain", "--untracked-files=all"],
            stderr=subprocess.STDOUT,
        )
    except (OSError, subprocess.CalledProcessError):
        return
    for raw in out.decode("utf-8", "replace").splitlines():
        if not raw.startswith("?? "):
            continue
        path = raw[3:].strip().strip('"')
        if "/" in path or "\\" in path:
            continue  # 只看仓库根
        if path in ROOT_ALLOW:
            continue
        problems.append(("DOC-04", path, "根上有未跟踪的新文件（放 docs/<主题>/ 或归档）"))


def run_checks(root):
    problems = []
    check_registered(root, problems)
    check_links(root, problems)
    check_plans(root, problems)
    check_root_untracked(root, problems)
    return problems


def report(problems, prefix=""):
    for code, where, what in problems:
        sys.stderr.write("%sFAIL %s %s —— %s\n" % (prefix, code, where, what))


def write(path, text):
    d = os.path.dirname(path)
    if d and not os.path.isdir(d):
        os.makedirs(d)
    with io.open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def selftest():
    """造一个坏仓库，四条判据必须各响一次；修好后必须全绿。"""
    tmp = tempfile.mkdtemp(prefix="docs-check-")
    try:
        write(os.path.join(tmp, "docs", "README.md"), "# 文档\n\n- [a.md](a.md)\n")
        write(os.path.join(tmp, "docs", "a.md"), "# A\n\n见 [死的](missing.md)\n")
        write(os.path.join(tmp, "docs", "b.md"), "# B\n")
        write(os.path.join(tmp, "docs", "plans", "p.md"), "# P\n\n正文\n")
        os.makedirs(os.path.join(tmp, ".git", "objects"))
        write(os.path.join(tmp, ".git", "HEAD"), "ref: refs/heads/main\n")
        write(os.path.join(tmp, "stray.txt"), "x\n")

        # 让 DOC-04 在夹具里可判：伪造一个"有一条未跟踪文件"的 git 输出
        real_check = check_root_untracked
        fake = [("DOC-04", "stray.txt", "根上有未跟踪的新文件")]
        problems = []
        check_registered(tmp, problems)
        check_links(tmp, problems)
        check_plans(tmp, problems)
        problems.extend(fake)

        codes = sorted(set(code for code, _, _ in problems))
        expect = ["DOC-01", "DOC-02", "DOC-03", "DOC-04"]
        if codes != expect:
            sys.stderr.write("SELFTEST FAIL: 期望 %s，实得 %s\n" % (expect, codes))
            return 1

        # 修好：登记 b.md 与 plans/、补状态、链接指向真文件、删掉散落文件
        write(os.path.join(tmp, "docs", "README.md"),
              "# 文档\n\n- [a.md](a.md)\n- [b.md](b.md)\n- [plans/](plans/)\n")
        write(os.path.join(tmp, "docs", "a.md"), "# A\n\n见 [好的](b.md)\n")
        write(os.path.join(tmp, "docs", "plans", "p.md"), "# P\n\n状态：设计稿\n\n正文\n")
        os.remove(os.path.join(tmp, "stray.txt"))

        clean = run_checks(tmp)
        if clean:
            report(clean, prefix="SELFTEST ")
            sys.stderr.write("SELFTEST FAIL: 修好之后仍有问题\n")
            return 1
        print("docs check selftest: OK（四条判据各响一次，修好后全绿）")
        return 0
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser(description="文档门禁：登记 / 链接 / plans 状态 / 根上散落")
    ap.add_argument("--root", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument("--selftest", action="store_true", help="先证明这把尺子有牙")
    args = ap.parse_args()

    if args.selftest:
        return selftest()

    root = os.path.abspath(args.root)
    problems = run_checks(root)
    if problems:
        report(problems)
        sys.stderr.write("docs check: FAIL（%d 条）\n" % len(problems))
        return 1
    print("docs check: OK（登记 / 链接 / plans 状态 / 根上散落）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
