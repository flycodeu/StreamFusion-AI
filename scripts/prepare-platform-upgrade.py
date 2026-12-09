"""Produce a one-time MySQL copy-forward upgrade from the pre-device Platform schema."""

import argparse
import base64
import hmac
import json
import os
import re
import sys
from pathlib import Path
from urllib.parse import urlsplit

import pymysql
import yaml
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

ROOT = Path(__file__).resolve().parents[1]
BASELINE = ROOT / "platform-api/sql/streamfusion-mysql.sql"
CATALOG_TABLES = {"algo_scenario", "algo_scenario_category"}
TASK_TABLES = {"algo_task", "algo_task_version", "algo_task_assignment", "algo_task_operation",
               "algo_task_scenario_ref", "algo_task_result", "algo_task_result_receipt", "algo_node"}
NEW_TABLES = {"algo_node_profile", "algo_node_capability", "sys_watermark_policy", "camera_group_history", "camera_device_group", "camera_device_source", "camera_channel_source"} | CATALOG_TABLES | TASK_TABLES
TREE_TABLES = {"sys_dept", "sys_menu", "camera_group"}
OMIT = {
    "camera_device": {"source_id", "external_device_key", "external_device_ref"},
    "camera_channel": {"external_channel_key", "external_channel_ref", "group_id"},
    "camera_status_check": {"valid_until"},
    "camera_status_snapshot": {"valid_until"},
}
KINDS = {
    "RTSP",
    "ONVIF",
    "HIKVISION",
    "HIK_PLATFORM",
    "DAHUA",
    "RTMP",
    "FLV",
    "HLS",
    "CRTSP",
    "GB28181",
}


class UpgradeError(Exception):
    """An incompatible source can be corrected before generating the SQL again."""


def identifier(name):
    if not re.fullmatch(r"[A-Za-z0-9_]{1,64}", name):
        raise UpgradeError("Invalid SQL identifier")
    return chr(96) + name + chr(96)


def columns_sql(columns, alias=None):
    return ", ".join((alias + "." if alias else "") + identifier(column) for column in columns)


def mysql_config(path, source):
    config = yaml.safe_load(path.read_text(encoding="utf-8-sig"))
    datasource = config["spring"]["datasource"]
    url = urlsplit(setting(datasource["url"]).removeprefix("jdbc:"))
    if url.scheme != "mysql" or url.hostname is None or url.username or url.password:
        raise UpgradeError("Expected a MySQL JDBC URL without embedded credentials")
    return dict(
        host=url.hostname,
        port=url.port or 3306,
        user=setting(datasource["username"]),
        password=setting(datasource.get("password", "")),
        database=source or url.path[1:],
        charset="utf8mb4",
        connect_timeout=5,
        read_timeout=30,
    ), config["platform"]["camera"]


def setting(value):
    value = str(value) if value is not None else ""
    match = re.fullmatch(r"\$\{([A-Za-z_][A-Za-z0-9_]*)(?::(.*))?\}", value)
    if not match:
        return value
    resolved = os.environ.get(match[1], match[2])
    if resolved is None:
        raise UpgradeError("Missing environment setting " + match[1])
    return resolved


def aes_for(key_id, keys):
    try:
        secret = base64.b64decode(setting(keys[key_id]), validate=True)
        if len(secret) != 32:
            raise ValueError
    except (KeyError, ValueError):
        raise UpgradeError("Camera key is missing or invalid") from None
    return AESGCM(hmac.digest(secret, b"StreamFusion/camera/v1/encryption", "sha256"))


def locator_values(row, config):
    profile_id, source_id, kind = row["profile_id"], row["source_id"], row["locator_kind"]
    if kind not in KINDS:
        raise UpgradeError(f"Unsupported locator kind for profile {profile_id}")
    old_fields = (
        ("rtsp_secret", "rtsp_encryption_key_id")
        if kind == "RTSP"
        else ("protocol_secret", "protocol_encryption_key_id")
    )
    prefix, key_column = old_fields
    aad = f"camera_profile_locator/{source_id}/{profile_id}/{kind}".encode()
    try:
        plain = aes_for(row[key_column], config["keys"]).decrypt(
            row[prefix + "_nonce"], row[prefix + "_ciphertext"] + row[prefix + "_tag"], aad
        )
        value = json.loads(plain)
        if not isinstance(value, dict):
            raise ValueError
        if kind == "RTSP":
            mode = row["rtsp_host_mode"]
            if mode not in ("SOURCE", "EXPLICIT") or row["rtsp_transport"] != "TCP":
                raise ValueError
            if not (
                isinstance(value.get("encodedPath"), str)
                and value["encodedPath"].startswith("/")
                and isinstance(value.get("rawQuery"), str)
            ):
                raise ValueError
            value.update(hostMode=mode, transport="TCP")
            if mode == "EXPLICIT":
                if not row["rtsp_host"] or not 1 <= row["rtsp_port"] <= 65535:
                    raise ValueError
                value.update(host=row["rtsp_host"], port=row["rtsp_port"])
        if kind == "ONVIF" and not all(
            value.get(field) for field in ("serviceNamespace", "serviceEndpoint", "profileToken")
        ):
            raise ValueError
        key_id = setting(config["active-key-id"])
        identifier(key_id.replace("-", "_"))
        new_aes = aes_for(key_id, config["keys"])
        nonce = os.urandom(12)
        new_plain = json.dumps(
            value, sort_keys=True, ensure_ascii=False, separators=(",", ":")
        ).encode()
        if not 0 < len(new_plain) <= 16000:
            raise ValueError
        combined = new_aes.encrypt(nonce, new_plain, aad)
        if new_aes.decrypt(nonce, combined, aad) != new_plain:
            raise ValueError
        return profile_id, row["source_fingerprint"], key_id, nonce, combined[:-16], combined[-16:]
    except (InvalidTag, UpgradeError, TypeError, ValueError, KeyError):
        raise UpgradeError(
            f"Cannot convert encrypted locator for profile {profile_id} ({kind})"
        ) from None


def read_columns(cursor):
    cursor.execute(
        "SELECT TABLE_NAME AS name, COLUMN_NAME AS column_name, EXTRA AS extra "
        "FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
        "ORDER BY TABLE_NAME, ORDINAL_POSITION"
    )
    tables = {}
    for row in cursor.fetchall():
        tables.setdefault(row["name"], [])
        if not re.search(r"(?:STORED|VIRTUAL) GENERATED", row["extra"]):
            tables[row["name"]].append(row["column_name"])
    return tables


def encrypted_rows(cursor, old_columns, camera_config):
    fields = ", ".join(
        f"COALESCE(HEX(CAST({identifier(field)} AS BINARY)), '-')" for field in old_columns
    )
    fingerprint = f"SHA2(CONCAT_WS(':', {fields}), 256)"
    cursor.execute(
        f"SELECT *, {fingerprint} AS source_fingerprint "
        "FROM camera_profile_locator ORDER BY profile_id"
    )
    converted = [locator_values(row, camera_config) for row in cursor.fetchall()]
    return fingerprint, converted


def insert(table, target_columns, select):
    return f"INSERT INTO {identifier(table)} ({columns_sql(target_columns)})\n{select};"


def copy_table(table, fields, source):
    if table in TREE_TABLES:
        tree = (
            f"WITH RECURSIVE tree AS (SELECT id, 0 AS depth FROM {source} WHERE parent_id IS NULL "
        )
        tree += (
            f"UNION ALL SELECT c.id, p.depth+1 FROM {source} c JOIN tree p ON c.parent_id=p.id)\n"
        )
        return insert(
            table,
            fields,
            tree + f"SELECT {columns_sql(fields, 's')} FROM {source} s "
            "JOIN tree t ON t.id=s.id ORDER BY t.depth,s.id",
        )
    return insert(table, fields, f"SELECT {columns_sql(fields)} FROM {source}")


def camera_table(table, original, old):
    s = old(table)
    if table == "camera_device":
        fields = [c for c in original if c not in OMIT[table]]
        # In the legacy schema only a channel could be disabled.
        lifecycle = (
            f"CASE WHEN EXISTS(SELECT 1 FROM {old('camera_channel')} c WHERE c.device_id=d.id "
            "AND c.lifecycle IN ('ENABLED','DISABLED')) THEN 'ENABLED' "
            "ELSE 'PENDING_ASSIGNMENT' END"
        )
        return [
            insert(
                table,
                fields + ["lifecycle"],
                f"SELECT {columns_sql(fields, 'd')}, {lifecycle} FROM {s} d",
            ),
            insert(
                table,
                [
                    "id",
                    "local_name",
                    "source_name",
                    "device_type",
                    "lifecycle",
                    "created_at",
                    "updated_at",
                    "created_by",
                    "updated_by",
                ],
                "SELECT id, name, source_name, 'UNKNOWN', "
                "CASE lifecycle WHEN 'PENDING_ASSIGNMENT' THEN lifecycle ELSE 'ENABLED' END, "
                "created_at, updated_at, created_by, updated_by "
                f"FROM {old('camera_channel')} WHERE device_id IS NULL",
            ),
        ]
    if table == "camera_channel":
        fields = [
            c
            for c in original
            if c not in OMIT[table] | {"default_preview_profile_id", "device_id"}
        ]
        return [
            insert(
                table,
                fields + ["device_id"],
                f"SELECT {columns_sql(fields)}, COALESCE(device_id,id) FROM {s}",
            )
        ]
    if table == "camera_profile_locator":
        fields = [
            "profile_id",
            "source_id",
            "locator_kind",
            "endpoint_purpose",
            "identity_digest",
            "created_at",
            "updated_at",
        ]
        return [
            insert(
                table,
                fields + ["config_key_id", "config_nonce", "config_ciphertext", "config_tag"],
                f"SELECT {columns_sql(fields, 's')}, m.key_id, m.nonce, m.ciphertext, m.tag "
                f"FROM {s} s JOIN migration_locators m ON m.profile_id=s.profile_id",
            )
        ]
    if table == "camera_status_plan_target":
        fields = [c for c in original if c != "camera_id"]
        return [
            insert(
                table,
                fields + ["channel_id", "device_id"],
                f"SELECT {columns_sql(fields, 's')}, s.camera_id, COALESCE(c.device_id,c.id) "
                f"FROM {s} s JOIN {old('camera_channel')} c ON c.id=s.camera_id",
            )
        ]
    if table == "camera_access_import_item":
        fields = [c for c in original if c != "camera_id"]
        return [
            insert(
                table, fields + ["channel_id"], f"SELECT {columns_sql(fields)}, camera_id FROM {s}"
            )
        ]
    if table == "camera_user_device_grant":
        channels, grants = old("camera_channel"), old("camera_user_channel_grant")
        return [
            copy_table(table, original, s),
            insert(
                table,
                ["user_id", "device_id", "created_at", "created_by"],
                f"SELECT g.user_id, g.device_id, g.created_at, g.created_by FROM (\n"
                " SELECT x.user_id, COALESCE(c.device_id,c.id) AS device_id, "
                "x.created_at, x.created_by,\n"
                " ROW_NUMBER() OVER(PARTITION BY x.user_id, COALESCE(c.device_id,c.id) "
                f"ORDER BY x.created_at,x.channel_id) AS rn FROM {grants} x "
                f"JOIN {channels} c ON c.id=x.channel_id\n"
                f") g LEFT JOIN {s} previous "
                "ON previous.user_id=g.user_id AND previous.device_id=g.device_id\n"
                "WHERE g.rn=1 AND previous.user_id IS NULL",
            ),
        ]
    return [copy_table(table, [c for c in original if c not in OMIT.get(table, set())], s)]


def catalog_menu_ready(old):
    menu, role = old("sys_menu"), old("sys_role")
    return (
        f"EXISTS(SELECT 1 FROM {role} WHERE code='SUPER_ADMIN' AND status='ENABLED') "
        f"AND EXISTS(SELECT 1 FROM {menu} WHERE id=1001 AND type='DIRECTORY' AND parent_id IS NULL) "
        f"AND NOT EXISTS(SELECT 1 FROM {menu} WHERE id IN (1015,1016,1107,1200,1201,1202,1203) "
        "OR route_name='MonitorOnlineUsers' OR path='/monitor/OnlineUsers' OR component_key='/monitor/OnlineUsers' OR module_key='online_user' "
        "OR route_name='SystemWatermark' OR path='/system/security' OR component_key='/system/Security' OR module_key='watermark' "
        "OR (parent_id IS NULL AND name IN ('算法场景','算法管理')) OR route_name IN ('AlgorithmScenarios','AlgorithmCategories','AlgorithmTasks','AlgorithmResults') "
        "OR path IN ('/algorithm/scenarios','/algorithm/categories','/algorithm/tasks','/algorithm/recognition-results') "
        "OR component_key IN ('/algorithm/Scenarios','/algorithm/Categories','/algorithm/Tasks','/algorithm/Results') "
        "OR module_key IN ('algorithm_catalog','algorithm_category','algorithm_task','algorithm_result'))"
    )


def validate_catalog_menu(cursor):
    cursor.execute("SELECT " + catalog_menu_ready(identifier) + " AS ready")
    if not cursor.fetchone()["ready"]:
        raise UpgradeError(
            "Check enabled SUPER_ADMIN, system directory (1001) and available menu IDs "
            "(1015, 1016, 1107, 1200, 1201, 1202, 1203), route names, paths, components and modules."
        )


def validate_source_sql(old, fingerprint):
    ch, dev = old("camera_channel"), old("camera_device")
    return {
        "new_scenario_page_and_super_admin_grant_available": catalog_menu_ready(old),
        "unassigned_channel_is_manual_and_id_available": f"NOT EXISTS(SELECT 1 FROM {ch} c "
        f"JOIN {old('camera_source')} s ON s.id=c.source_id "
        f"LEFT JOIN {dev} d ON d.id=c.id WHERE c.device_id IS NULL AND (d.id IS NOT NULL "
        "OR c.mapping_origin<>'MANUAL' OR s.connection_category NOT IN('RTSP','STREAM')))",
        "single_group_per_device": f"NOT EXISTS(SELECT 1 FROM {ch} WHERE group_id IS NOT NULL "
        "AND lifecycle<>'PENDING_ASSIGNMENT' GROUP BY COALESCE(device_id,id) HAVING COUNT(DISTINCT group_id)>1)",
        "unassigned_device_source_key_available": f"NOT EXISTS(SELECT 1 FROM {ch} c "
        f"JOIN {dev} d ON d.source_id=c.source_id "
        "AND d.external_device_key=CONCAT('manual:', c.id) WHERE c.device_id IS NULL)",
        "no_active_camera_plan": f"NOT EXISTS(SELECT 1 FROM {old('camera_status_plan')} "
        "WHERE state='ACTIVE' AND end_at>NOW(3))",
        "no_inflight_camera_work": f"NOT EXISTS(SELECT 1 FROM {old('camera_status_check')} "
        "WHERE execution_state IN('QUEUED','RUNNING')) "
        f"AND NOT EXISTS(SELECT 1 FROM {old('camera_access_job')} "
        "WHERE status IN('QUEUED','RUNNING')) "
        f"AND NOT EXISTS(SELECT 1 FROM {old('preview_viewer')})",
        "all_plan_channels_present_and_unique_per_device": f"NOT EXISTS(SELECT 1 "
        f"FROM {old('camera_status_plan_target')} t "
        f"LEFT JOIN {ch} c ON c.id=t.camera_id GROUP BY t.plan_id,COALESCE(c.device_id,c.id) "
        "HAVING COUNT(*)>1 OR COUNT(c.id)=0)",
        "source_locator_count_matches_prepared_envelopes": f"(SELECT COUNT(*) "
        f"FROM {old('camera_profile_locator')})=(SELECT COUNT(*) FROM migration_locators)",
        "source_locator_rows_match_prepared_envelopes": f"NOT EXISTS(SELECT 1 FROM (SELECT "
        f"profile_id, {fingerprint} AS signature FROM {old('camera_profile_locator')}) s "
        "LEFT JOIN migration_locators m ON m.profile_id=s.profile_id "
        "WHERE m.profile_id IS NULL OR m.source_fingerprint<>s.signature)",
    }


def guard(title, condition):
    return (
        f"SELECT '{title}' AS upgrade_check;\nINSERT INTO migration_guard VALUES (({condition}));"
    )


def assemble(source_name, destination, columns, fingerprint, locators):
    def old(table):
        return f"{identifier(source_name)}.{identifier(table)}"

    baseline = BASELINE.read_text(encoding="utf-8")
    ddl = re.findall(
        r"(?m)^(?:CREATE TABLE|CREATE (?:UNIQUE )?INDEX|"
        r"ALTER TABLE camera_channel ADD CONSTRAINT)[^;]+;",
        baseline,
    )
    create_table = re.compile(r"CREATE TABLE (?:IF NOT EXISTS )?(\w+)")
    tables = [match[1] for line in ddl if (match := create_table.match(line))]
    optional = {"flyway_schema_history"} & columns.keys()
    if not TASK_TABLES.issubset(tables) or set(columns) - optional != (set(tables) - NEW_TABLES) | {
        "camera_user_channel_grant"
    }:
        raise UpgradeError("Source table set does not match the preceding Platform schema")
    if (
        "source_id" not in columns["camera_device"]
        or "rtsp_secret_ciphertext" not in columns["camera_profile_locator"]
    ):
        raise UpgradeError("Source does not use the preceding camera schema")
    script = [
        "-- One-time copy-forward upgrade. Stop source writers before MySQL batch execution.",
        "-- Source remains readable for rollback. The new target is required to be absent.",
        "SET NAMES utf8mb4;",
        "SET time_zone='+08:00';",
        "SET FOREIGN_KEY_CHECKS=1;",
        f"CREATE DATABASE {identifier(destination)} "
        "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_ci;",
        f"USE {identifier(destination)};",
        "CREATE TEMPORARY TABLE migration_guard(passed TINYINT NOT NULL, "
        "CONSTRAINT sf_upgrade_validation CHECK(passed=1));",
        "CREATE TEMPORARY TABLE migration_locators(profile_id BIGINT PRIMARY KEY, "
        "source_fingerprint CHAR(64) NOT NULL, key_id VARCHAR(64) NOT NULL, "
        "nonce BINARY(12) NOT NULL, "
        "ciphertext VARBINARY(16384) NOT NULL, tag BINARY(16) NOT NULL);",
    ]
    for profile, checksum, key_id, nonce, ciphertext, tag in locators:
        script.append(
            f"INSERT INTO migration_locators VALUES ({profile},'{checksum}','{key_id}',"
            f"X'{nonce.hex()}',X'{ciphertext.hex()}',X'{tag.hex()}');"
        )
    script += [guard(title, sql) for title, sql in validate_source_sql(old, fingerprint).items()]
    category_seed = re.search(r"(?m)^INSERT INTO algo_scenario_category [^;]+;", baseline)
    if category_seed is None:
        raise UpgradeError("Missing initial scenario categories in the schema")
    for statement in ddl:
        script.append(statement)
        match = create_table.match(statement)
        if match and match[1] == "algo_scenario_category":
            script.append(category_seed[0])
    if optional:
        script.append(f"CREATE TABLE flyway_schema_history LIKE {old('flyway_schema_history')};")
    script += ["SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;", "START TRANSACTION;"]
    for table in tables:
        if table not in NEW_TABLES:
            script += camera_table(table, columns[table], old)
        elif table == "camera_device_group":
            script.append(
                insert(
                    table,
                    ["device_id", "group_id"],
                    f"SELECT DISTINCT COALESCE(device_id,id),group_id FROM {old('camera_channel')} "
                    "WHERE group_id IS NOT NULL AND lifecycle<>'PENDING_ASSIGNMENT'",
                )
            )
        elif table == "camera_group_history":
            script += ["SET @baseline_at=CURRENT_TIMESTAMP(6);",
                       "INSERT INTO camera_group_history(subject_kind,subject_id,target_id,effective_at) "
                       "SELECT 'GROUP',id,parent_id,@baseline_at FROM camera_group UNION ALL "
                       "SELECT 'DEVICE',device_id,group_id,@baseline_at FROM camera_device_group;"]
        elif table == "camera_device_source":
            script.append(
                insert(
                    table,
                    ["source_id", "external_device_key", "device_id"],
                    f"SELECT source_id,external_device_key,id FROM {old('camera_device')} "
                    "UNION ALL SELECT source_id,CONCAT('manual:',id),id "
                    f"FROM {old('camera_channel')} WHERE device_id IS NULL",
                )
            )
        elif table == "camera_channel_source":
            script.append(
                insert(
                    table,
                    ["source_id", "external_channel_key", "channel_id"],
                    f"SELECT source_id,external_channel_key,id FROM {old('camera_channel')}",
                )
            )
    script.append(
        f"UPDATE camera_channel c JOIN {old('camera_channel')} s ON s.id=c.id "
        "SET c.default_preview_profile_id=s.default_preview_profile_id "
        "WHERE s.default_preview_profile_id IS NOT NULL;"
    )
    if optional:
        table = "flyway_schema_history"
        script.append(copy_table(table, columns[table], old(table)))
    for table in sorted(
        (set(tables) - NEW_TABLES - {"camera_device", "camera_user_device_grant"}) | optional
    ):
        script.append(
            guard(
                "row_count_" + table,
                f"(SELECT COUNT(*) FROM {identifier(table)})=(SELECT COUNT(*) FROM {old(table)})",
            )
        )
    script.append(
        guard(
            "device_count_including_unassigned",
            f"(SELECT COUNT(*) FROM camera_device)=(SELECT COUNT(*) FROM {old('camera_device')})"
            f"+(SELECT COUNT(*) FROM {old('camera_channel')} WHERE device_id IS NULL)",
        )
    )
    script.append(
        guard(
            "device_source_count_including_unassigned",
            "(SELECT COUNT(*) FROM camera_device_source)="
            f"(SELECT COUNT(*) FROM {old('camera_device')})"
            f"+(SELECT COUNT(*) FROM {old('camera_channel')} WHERE device_id IS NULL)",
        )
    )
    # Add the new menu tree and super-admin grants after validating the copied rows.
    menu_block = baseline.split("-- BEGIN ALGORITHM CATALOG MENU", 1)[1].split(
        "-- END ALGORITHM CATALOG MENU", 1
    )[0]
    script.extend(re.findall(r"(?m)^INSERT INTO [^;]+;", menu_block))
    for pattern in (r"(?m)^INSERT INTO sys_watermark_policy [^;]+;",
                    r"(?m)^INSERT INTO sys_menu [^;]+?\nVALUES\s+\(1015,\s*1001,[^;]+;"):
        seed = re.search(pattern, baseline)
        if seed is None:
            raise UpgradeError("Missing watermark policy or menu seed")
        script.append(seed[0])
    script.append("INSERT INTO sys_role_menu(role_id,menu_id) SELECT r.id,m.id FROM sys_role r "
                  "JOIN sys_menu m ON m.id IN (1015,1202,1107,1201,1203) "
                  "WHERE r.code='SUPER_ADMIN' AND r.status='ENABLED';")
    script += [
        "COMMIT;",
        (BASELINE.parent / "upgrade" / "在线用户与超管菜单一致增量.sql").read_text(encoding="utf-8"),
        (BASELINE.parent / "upgrade" / "五域导航增量.sql").read_text(encoding="utf-8"),
        (BASELINE.parent / "upgrade" / "节点管理菜单增量.sql").read_text(encoding="utf-8"),
        "SELECT DATABASE() AS upgraded_database, "
        "(SELECT COUNT(*) FROM camera_device) AS devices, "
        "(SELECT COUNT(*) FROM camera_channel) AS channels, "
        "(SELECT COUNT(*) FROM camera_stream_profile) AS profiles;",
    ]
    return "\n\n".join(script) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--config",
        type=Path,
        required=True,
        help="Private Platform YAML containing database and camera key settings",
    )
    parser.add_argument("--source", help="Database to read, default from the JDBC URL")
    parser.add_argument(
        "--target", required=True, help="New database name created by the generated script"
    )
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    database, camera = mysql_config(args.config, args.source)
    source = database["database"]
    identifier(source)
    identifier(args.target)
    if source.casefold() == args.target.casefold():
        raise UpgradeError("Source and target database names must differ")
    with (
        pymysql.connect(**database, cursorclass=pymysql.cursors.DictCursor) as conn,
        conn.cursor() as cursor,
    ):
        cursor.execute("SET time_zone='+08:00'")
        cursor.execute("START TRANSACTION READ ONLY")
        columns = read_columns(cursor)
        if "rtsp_secret_ciphertext" not in columns.get("camera_profile_locator", ()):
            raise UpgradeError("Source does not have the legacy locator layout")
        validate_catalog_menu(cursor)
        fingerprint, locators = encrypted_rows(cursor, columns["camera_profile_locator"], camera)
        script = assemble(source, args.target, columns, fingerprint, locators)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8", newline="\n") as output:
        output.write(script)
    print(
        f"Prepared upgrade {source} -> {args.target}. {len(locators)} encrypted locators verified."
    )


if __name__ == "__main__":
    try:
        main()
    except UpgradeError as error:
        sys.exit(str(error))
    except pymysql.MySQLError as error:
        sys.exit(f"Could not read the legacy database. MySQL error {error.args[0]}.")
    except (OSError, KeyError, TypeError, ValueError, yaml.YAMLError):
        sys.exit("Check config, SQL path, and output. The output file must not already exist.")
