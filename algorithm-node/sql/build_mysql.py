"""Assemble the empty-database snapshot in foreign-key order."""

import argparse
from pathlib import Path

SQL = Path(__file__).resolve().parent
HEADER = (
    "-- StreamFusion 算法节点 MySQL 8 空库初始化，按外键依赖顺序汇总。"
    "已有库使用 manage.py migrate。\n"
    "SET NAMES utf8mb4;\n\n"
)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="比较汇总文件与逐表 SQL")
    args = parser.parse_args()
    sources = sorted((SQL / "mysql").glob("*/*.sql"), key=lambda path: path.name)
    if not sources:
        raise SystemExit("没有找到逐表 SQL")
    assembled = HEADER + "\n".join(path.read_text(encoding="utf-8") for path in sources)
    target = SQL / "streamfusion-node-mysql.sql"
    if args.check:
        if assembled != target.read_text(encoding="utf-8"):
            raise SystemExit("请运行 build_mysql.py 重新汇总")
    else:
        target.write_text(assembled, encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
