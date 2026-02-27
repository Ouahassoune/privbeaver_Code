#!/usr/bin/env python3
"""
DOP-SQL Executor with query validation and database URL support

DEFINITIVE FIX for Ubuntu/VM thread exhaustion:
- Limits numpy/scipy/OpenBLAS internal threads (avant tout import)
- Uses spawn instead of fork (evite d'heriter les threads JVM)
- Augmente les limites de ressources depuis Python (sans sudo)
- Limite le pool multiprocessing a 2 workers max
"""

import os
import sys

# ============================================================
# FIX 1 : Limiter les threads internes numpy/scipy/OpenBLAS
# DOIT etre fait AVANT tout import de numpy ou scipy
# Sur VM 4GB + JVM active, numpy cree des threads qui epuisent
# la limite systeme (ulimit -u = 15149 sur votre machine)
# ============================================================
os.environ["OMP_NUM_THREADS"] = "1"
os.environ["OPENBLAS_NUM_THREADS"] = "1"
os.environ["MKL_NUM_THREADS"] = "1"
os.environ["VECLIB_MAXIMUM_THREADS"] = "1"
os.environ["NUMEXPR_NUM_THREADS"] = "1"
os.environ["BLIS_NUM_THREADS"] = "1"

import json
import argparse
import multiprocessing
import platform
import time
import re
# resource module is Unix-only - not available on Windows
try:
    import resource
    HAS_RESOURCE = True
except ImportError:
    HAS_RESOURCE = False


def raise_resource_limits():
    """Raise process limits on Linux/macOS. No-op on Windows."""
    if not HAS_RESOURCE:
        return  # Windows: no resource limits to manage
    try:
        soft, hard = resource.getrlimit(resource.RLIMIT_NPROC)
        print(f"Process limits - soft: {soft}, hard: {hard}", file=sys.stderr)

        if hard == resource.RLIM_INFINITY:
            new_soft = 65535
        elif hard > soft:
            new_soft = hard
        else:
            print("Process limit already at maximum", file=sys.stderr)
            return

        resource.setrlimit(resource.RLIMIT_NPROC, (new_soft, hard))
        print(f"Process limit raised to: {new_soft}", file=sys.stderr)

    except Exception as e:
        print(f"Warning: Could not raise resource limits: {e}", file=sys.stderr)


# ============================================================
# FIX 3 : Forcer spawn au lieu de fork
# fork() = copie tous les ~4000 threads JVM dans chaque worker
# spawn() = demarre un Python vide, zero thread herite
# Resultat : 4000 threads x N workers → EAGAIN avec fork
#            0 threads herites avec spawn → OK
# ============================================================
def setup_multiprocessing():
    try:
        current = multiprocessing.get_start_method(allow_none=True)
        if current is None:
            multiprocessing.set_start_method("spawn", force=True)
            print("Multiprocessing: spawn mode activated", file=sys.stderr)
        else:
            print(f"Multiprocessing: already set to '{current}'", file=sys.stderr)
    except RuntimeError as e:
        print(f"Warning: multiprocessing setup failed: {e}", file=sys.stderr)


# ============================================================
# FIX 4 : Limiter le nombre de workers crees par DOP-SQL
# Les algorithmes DOP-SQL creent cpu_count() workers
# Sur VM limitee, on plafonne a 2 workers maximum
# ============================================================
def patch_cpu_count(max_workers=2):
    original_cpu_count = multiprocessing.cpu_count

    def limited_cpu_count():
        real = original_cpu_count()
        limited = min(real, max_workers)
        print(f"CPU count limited: {real} → {limited}", file=sys.stderr)
        return limited

    multiprocessing.cpu_count = limited_cpu_count
    print(f"Worker pool limited to {max_workers} max", file=sys.stderr)


# Appliquer tous les fixes avant les imports lourds
raise_resource_limits()
setup_multiprocessing()
patch_cpu_count(max_workers=2)

# Imports DOP-SQL apres les fixes
from pathlib import Path

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, SCRIPT_DIR)

from pglast import parser
from pglast import ast
from src.util import config, pg_single, get_schema
from src.parser import check_type
import src.process
import random

# Config file paths
config_file = os.path.join(SCRIPT_DIR, "config", "parameter.config")
DB_CONFIG_FILE = os.getenv('DB_CONFIG_PATH', os.path.join(SCRIPT_DIR, 'database.ini'))

OPTIMAL = False


def load_unsupported_operations():
    """Load list of unsupported SQL operations."""
    config_path = os.path.join(SCRIPT_DIR, 'dopsql', 'unsupported_functions.txt')

    unsupported = set()

    try:
        with open(config_path, 'r') as f:
            for line in f:
                line = line.strip()
                if line and not line.startswith('#'):
                    unsupported.add(line.upper())
    except FileNotFoundError:
        unsupported = {'MEDIAN', 'PERCENTILE_CONT', 'PERCENTILE_DISC',
                       'DISTINCT ON', 'WINDOW', 'LATERAL'}

    return unsupported


def validate_query(query, unsupported_operations):
    """
    Validate SQL query for unsupported operations and functions.
    Returns: (is_valid, error_message)
    """
    try:
        import sqlparse
        from sqlparse.sql import Function
        from sqlparse.tokens import Name

        # Special check: SELECT * is not a SQL function but must be caught separately
        if '*' in unsupported_operations:
            if re.search(r'SELECT\s+\*', query, re.IGNORECASE):
                return False, "SELECT * is currently unsupported by DOP-SQL. Please specify column names explicitly (e.g. SELECT col1, col2 ...)."

        parsed = sqlparse.parse(query)

        if not parsed:
            return True, None

        query_upper = query.upper()
        found_functions = set()

        def extract_functions(tokens):
            for token in tokens:
                if isinstance(token, Function):
                    func_name = str(token.get_name()).upper()
                    found_functions.add(func_name)
                elif hasattr(token, 'tokens'):
                    extract_functions(token.tokens)
                elif token.ttype is Name.Builtin:
                    func_name = token.value.upper()
                    found_functions.add(func_name)

        for statement in parsed:
            extract_functions(statement.tokens)

        unsupported_funcs = found_functions.intersection(unsupported_operations - {'*'})
        if unsupported_funcs:
            funcs = ', '.join(sorted(unsupported_funcs))
            return False, f"{funcs} is currently unsupported by DOP-SQL."

        keyword_operations = {
            'DISTINCT ON', 'WINDOW', 'LATERAL', 'WITH RECURSIVE',
            'UNION ALL', 'INTERSECT', 'EXCEPT'
        }

        found_keywords = []
        for operation in unsupported_operations:
            if operation in keyword_operations and operation in query_upper:
                found_keywords.append(operation)

        if found_keywords:
            ops = ', '.join(sorted(found_keywords))
            return False, f"{ops} is currently unsupported by DOP-SQL."

        return True, None

    except Exception as e:
        print(f"Warning: Query validation failed: {e}", file=sys.stderr)
        return True, None


def get_relation(query):
    """Detect private tables in the query"""
    tables = ''.join(re.findall(r"SELECT .*? FROM (.*?) (?:WHERE|GROUP BY|LIMIT|ORDER BY|;|$)",
                                query, flags=re.IGNORECASE))
    supplier, customer = False, False

    if "lineitem" in tables or "partsupp" in tables or "supplier" in tables:
        supplier = True
    if "lineitem" in tables or "orders" in tables or "customer" in tables:
        customer = True

    if customer and supplier:
        return "customer,\nsupplier,"
    if customer:
        return "customer"
    if supplier:
        return "supplier"
    return ""


def parse_db_url(url):
    """Parse database URL to create database.ini"""
    pattern = r'postgresql://([^:]+):([^@]+)@([^:]+):(\d+)/(.+)'
    match = re.match(pattern, url)

    if not match:
        raise ValueError(f"Invalid database URL format: {url}")

    user, password, host, port, database = match.groups()

    return {
        'host': host,
        'port': port,
        'database': database,
        'user': user,
        'password': password
    }


def create_database_ini(db_info, config_path):
    """Create database.ini file"""
    config_content = f"""[postgresql]
host={db_info['host']}
port={db_info['port']}
database={db_info['database']}
user={db_info['user']}
password={db_info['password']}
"""
    with open(config_path, 'w') as f:
        f.write(config_content)


def main():
    argparser = argparse.ArgumentParser(description='DOP-SQL Privacy Tool')
    argparser.add_argument('--url', required=False, help='Database URL (postgresql://user:pass@host:port/db)')
    argparser.add_argument('--query', required=True, help='SQL query')
    argparser.add_argument('--seed', '-s', type=int,
                           help='Random seed',
                           default=round(time.time() * 1000))
    argparser.add_argument('--epsilon', '-e', type=float,
                           help='Privacy budget (epsilon)',
                           default=1.0)
    argparser.add_argument('--beta', '-b', type=float,
                           help='Beta parameter',
                           default=0.1)

    opt = argparser.parse_args()

    try:
        unsupported_operations = load_unsupported_operations()
        print(f"Loaded {len(unsupported_operations)} unsupported operations", file=sys.stderr)

        sql = opt.query.strip()
        if sql.endswith(';'):
            sql = sql[:-1]
        sql = " ".join(sql.split())

        if not sql:
            result = {"success": False, "error": "Empty query", "error_type": "VALIDATION_ERROR"}
            print(json.dumps(result))
            sys.exit(0)

        is_valid, error_msg = validate_query(sql, unsupported_operations)
        if not is_valid:
            result = {
                "success": False,
                "error": error_msg,
                "error_type": "UNSUPPORTED_OPERATION"
            }
            print(json.dumps(result))
            sys.exit(0)

        if opt.url:
            db_info = parse_db_url(opt.url)
            create_database_ini(db_info, DB_CONFIG_FILE)

        if not os.path.exists(DB_CONFIG_FILE):
            result = {
                "success": False,
                "error": f"Database config not found: {DB_CONFIG_FILE}",
                "error_type": "CONFIG_ERROR"
            }
            print(json.dumps(result))
            sys.exit(0)

        random.seed(opt.seed)

        dbsetting = config(DB_CONFIG_FILE)
        global_para = config(config_file, 'global')
        fast_para = config(config_file, 'FastSJA')
        multi_para = config(config_file, 'MultiQ')
        max_para = config(config_file, 'MaxSJA')

        global_para["epsilon"] = opt.epsilon

        root = parser.parse_sql(sql)
        private_relations = get_relation(sql)

        selectstmt = root[0].stmt
        if not isinstance(selectstmt, ast.SelectStmt):
            result = {
                "success": False,
                "error": "Query must be a SELECT statement",
                "error_type": "SYNTAX_ERROR"
            }
            print(json.dumps(result))
            sys.exit(0)

        check = check_type(private_relations)
        check(selectstmt)

        pk_file = os.path.join(SCRIPT_DIR, "config", "primary_keys.txt")
        fk_file = os.path.join(SCRIPT_DIR, "config", "foreign_keys.txt")
        table_file_path = os.path.join(SCRIPT_DIR, "config", "table.txt")

        pks = pg_single(dbsetting, pk_file)
        fks = pg_single(dbsetting, fk_file)

        with open(table_file_path, 'r') as table_file:
            q = table_file.read()

        schema = get_schema(dbsetting, q)

        para = dict(global_para)
        process = None

        if check.max is not None and check.groupby:
            para.update(multi_para)
            para.update(max_para)
            process = src.process.MultiMax(check.l, pks, fks, schema, para, dbsetting)

        elif check.max is not None:
            para.update(max_para)
            if check.l == 1:
                process = src.process.MaxSJA1(pks, fks, schema, para, dbsetting)
            elif check.l > 1:
                process = src.process.MaxSJA2(pks, fks, schema, para, dbsetting)
            else:
                para.update(fast_para)
                process = src.process.FastSJA(pks, fks, schema, para, dbsetting)

        elif check.groupby:
            para.update(multi_para)
            if check.selfjoin:
                process = src.process.MultiSJA(pks, fks, schema, para, dbsetting)
            else:
                process = src.process.MultiSJF(pks, fks, schema, para, dbsetting)

        else:
            para.update(fast_para)
            if OPTIMAL:
                process = src.process.OptSJA(pks, fks, schema, para, dbsetting)
            else:
                process = src.process.FastSJA(pks, fks, schema, para, dbsetting)

        if process is None:
            result = {
                "success": False,
                "error": "Could not determine appropriate algorithm for this query",
                "error_type": "PROCESSING_ERROR"
            }
            print(json.dumps(result))
            sys.exit(0)

        process.rewrite(sql, private_relations)
        process.get_input_result()
        process.process()

        results = process.noise_result

        if results is None:
            result = {
                "success": False,
                "error": "Processing failed - no results returned",
                "error_type": "PROCESSING_ERROR"
            }
            print(json.dumps(result))
            sys.exit(0)

        if isinstance(results, list):
            if not results:
                result = {"success": True, "columns": [], "rows": []}
            else:
                first_row = results[0]
                if isinstance(first_row, (list, tuple)):
                    columns = [f"column_{i+1}" for i in range(len(first_row))]
                    rows = []
                    for row in results:
                        row_dict = {}
                        for i, val in enumerate(row):
                            row_dict[columns[i]] = str(val) if val is not None else None
                        rows.append(row_dict)
                    result = {"success": True, "columns": columns, "rows": rows}
                else:
                    columns = ["result"]
                    rows = [{"result": str(val)} for val in results]
                    result = {"success": True, "columns": columns, "rows": rows}
        else:
            result = {
                "success": True,
                "columns": ["result"],
                "rows": [{"result": str(results)}]
            }

        print(json.dumps(result))
        sys.exit(0)

    except Exception as e:
        import traceback
        error_trace = traceback.format_exc()
        print(error_trace, file=sys.stderr)

        error_str = str(e).lower()
        error_type = "UNKNOWN"
        user_message = str(e)

        if "connection" in error_str or "connect" in error_str:
            error_type = "CONNECTION_ERROR"
            user_message = f"Database connection failed: {e}"
        elif "syntax" in error_str or "parse" in error_str:
            error_type = "SYNTAX_ERROR"
            user_message = f"SQL syntax error: {e}"
        elif "index out of range" in error_str or "tuple index" in error_str:
            error_type = "UNSUPPORTED_QUERY"
            user_message = "This SQL query structure is not supported by DOP-SQL. " + \
                           "Try simplifying your query or use a different privacy tool."
        elif "key" in error_str and "not found" in error_str:
            error_type = "CONFIG_ERROR"
            user_message = f"Configuration error: {e}"
        elif "eagain" in error_str or "pthread" in error_str or "thread" in error_str:
            error_type = "THREAD_ERROR"
            user_message = "System thread limit reached. Please restart DBeaver and try again."

        result = {
            "success": False,
            "error": user_message,
            "error_type": error_type,
            "traceback": error_trace
        }
        print(json.dumps(result))
        sys.exit(0)


if __name__ == '__main__':
    main()