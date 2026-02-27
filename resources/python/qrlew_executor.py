#!/usr/bin/env python3
"""
Qrlew Privacy Query Executor - WITH FORCED OUTPUT
"""

# Force unbuffered output immediately
import sys
import os
os.environ['PYTHONUNBUFFERED'] = '1'

# IMMEDIATE DEBUG
sys.stderr.write("=== SCRIPT STARTING ===\n")
sys.stderr.flush()

import json
import argparse

sys.stderr.write("Imports OK\n")
sys.stderr.flush()

from sqlalchemy import create_engine, text, inspect, MetaData

sys.stderr.write("SQLAlchemy imported\n")
sys.stderr.flush()


def load_unsupported_functions():
    """Load unsupported functions list"""
    script_dir = os.path.dirname(os.path.abspath(__file__))
    config_file = os.path.join(script_dir, 'qrlew', 'unsupported_functions.txt')
    
    unsupported = set()
    
    try:
        with open(config_file, 'r') as f:
            for line in f:
                func = line.strip().upper()
                if func and not func.startswith('#'):
                    unsupported.add(func)
    except FileNotFoundError:
        unsupported = {'MIN', 'MAX', 'PERCENTILE_CONT', 'PERCENTILE_DISC', 'MODE'}
    
    return unsupported


def validate_query(query, unsupported_functions):
    """Validate SQL query"""
    try:
        import re
        import sqlparse
        from sqlparse.sql import Function
        from sqlparse.tokens import Name

        # Special check: SELECT * is not a SQL function but must be caught separately
        if '*' in unsupported_functions:
            if re.search(r'SELECT\s+\*', query, re.IGNORECASE):
                return False, "SELECT * is currently unsupported by Qrlew. Please specify column names explicitly (e.g. SELECT col1, col2 ...)."

        parsed = sqlparse.parse(query)
        if not parsed:
            return False, "Invalid SQL query"
        
        found_functions = set()
        
        def extract_functions(tokens):
            for token in tokens:
                if isinstance(token, Function):
                    found_functions.add(str(token.get_name()).upper())
                elif hasattr(token, 'tokens'):
                    extract_functions(token.tokens)
                elif token.ttype is Name.Builtin:
                    found_functions.add(token.value.upper())
        
        for statement in parsed:
            extract_functions(statement.tokens)
        
        unsupported_found = found_functions.intersection(unsupported_functions - {'*'})
        
        if unsupported_found:
            funcs = ', '.join(sorted(unsupported_found))
            return False, f"{funcs} is currently unsupported by Qrlew."
        
        return True, None
        
    except Exception as e:
        sys.stderr.write(f"Validation warning: {e}\n")
        sys.stderr.flush()
        return True, None


def build_privacy_units_from_schema(engine):
    """Build simple privacy units"""
    inspector = inspect(engine)
    privacy_units = []
    
    for table_name in inspector.get_table_names():
        pk_constraint = inspector.get_pk_constraint(table_name)
        pk_columns = pk_constraint.get('constrained_columns', [])
        
        if not pk_columns:
            sys.stderr.write(f"Warning: Table '{table_name}' has no primary key\n")
            sys.stderr.flush()
            continue
        
        pk_column = pk_columns[0]
        privacy_units.append((table_name, [], pk_column))
    
    sys.stderr.write(f"Built {len(privacy_units)} privacy units\n")
    sys.stderr.flush()
    
    return privacy_units


def execute_privacy_query(db_url, query, epsilon, delta):
    """Execute privacy query"""
    try:
        sys.stderr.write("Starting execution...\n")
        sys.stderr.flush()
        
        # Load unsupported functions
        unsupported_functions = load_unsupported_functions()
        sys.stderr.write(f"Loaded {len(unsupported_functions)} unsupported functions\n")
        sys.stderr.flush()
        
        # Validate query
        is_valid, error_msg = validate_query(query, unsupported_functions)
        if not is_valid:
            return {
                "success": False,
                "error": error_msg,
                "error_type": "UNSUPPORTED_FUNCTION"
            }
        
        # Connect to database
        sys.stderr.write("Connecting to database...\n")
        sys.stderr.flush()
        
        engine = create_engine(db_url)
        
        sys.stderr.write("Loading database schema...\n")
        sys.stderr.flush()
        
        # Import pyqrlew
        try:
            from pyqrlew.io.dataset import dataset_from_database
            sys.stderr.write("pyqrlew imported successfully\n")
            sys.stderr.flush()
        except ImportError as e:
            sys.stderr.write(f"ERROR importing pyqrlew: {e}\n")
            sys.stderr.flush()
            return {
                "success": False,
                "error": f"Failed to import pyqrlew: {e}",
                "error_type": "DEPENDENCY_ERROR"
            }
        
        # Load dataset
        sys.stderr.write("Loading dataset from database...\n")
        sys.stderr.flush()
        
        ds = dataset_from_database(
            name="privacy_db",
            engine=engine,
            ranges=True
        )
        
        sys.stderr.write("Building privacy units...\n")
        sys.stderr.flush()
        
        privacy_unit = build_privacy_units_from_schema(engine)
        
        if not privacy_unit:
            privacy_unit = []
        
        sys.stderr.write(f"Rewriting query with epsilon={epsilon}, delta={delta}...\n")
        sys.stderr.flush()
        
        # Rewrite query
        relation = ds.relation(query)
        rewritten = relation.rewrite_with_differential_privacy(
            dataset=ds,
            privacy_unit=privacy_unit,
            epsilon_delta={"epsilon": epsilon, "delta": delta}
        )
        
        dp_query = rewritten.relation().to_query()
        
        sys.stderr.write("Executing DP query...\n")
        sys.stderr.flush()
        
        # Execute
        with engine.connect() as conn:
            result = conn.execute(text(dp_query)).mappings().all()
        
        # Format results
        if not result:
            return {
                "success": True,
                "columns": [],
                "rows": []
            }
        
        columns = list(result[0].keys())
        
        rows = []
        for row in result:
            row_dict = {}
            for col in columns:
                value = row[col]
                row_dict[col] = str(value) if value is not None else None
            rows.append(row_dict)
        
        sys.stderr.write(f"Success! Returned {len(rows)} rows\n")
        sys.stderr.flush()
        
        return {
            "success": True,
            "columns": columns,
            "rows": rows
        }
        
    except Exception as e:
        import traceback
        error_trace = traceback.format_exc()
        
        sys.stderr.write("=== ERROR ===\n")
        sys.stderr.write(error_trace)
        sys.stderr.write("\n")
        sys.stderr.flush()
        
        error_str = str(e).lower()
        error_type = "UNKNOWN"
        user_message = str(e)
        
        if "connection" in error_str:
            error_type = "CONNECTION_ERROR"
            user_message = f"Database connection failed: {e}"
        elif "module" in error_str:
            error_type = "DEPENDENCY_ERROR"
            user_message = f"Missing Python package: {e}"
        elif "syntax" in error_str or "parse" in error_str:
            error_type = "SYNTAX_ERROR"
            user_message = f"SQL syntax error: {e}"
        elif "qrlew" in error_str:
            error_type = "QRLEW_ERROR"
            user_message = f"Qrlew error: {e}"
        
        return {
            "success": False,
            "error": user_message,
            "error_type": error_type,
            "traceback": error_trace
        }


def main():
    """Main entry point"""
    sys.stderr.write("=== MAIN STARTING ===\n")
    sys.stderr.flush()
    
    parser = argparse.ArgumentParser(description='Qrlew Privacy Query Executor')
    parser.add_argument('--url', required=True, help='Database URL')
    parser.add_argument('--query', required=True, help='SQL query')
    parser.add_argument('--epsilon', type=float, default=1.0, help='Privacy budget')
    parser.add_argument('--delta', type=float, default=1e-10, help='Failure probability')
    
    args = parser.parse_args()
    
    sys.stderr.write(f"Arguments parsed: epsilon={args.epsilon}, delta={args.delta}\n")
    sys.stderr.flush()
    
    # Execute query
    result = execute_privacy_query(
        args.url,
        args.query,
        args.epsilon,
        args.delta
    )
    
    # Output JSON - FORCE IT!
    json_output = json.dumps(result)
    
    sys.stderr.write("=== OUTPUTTING JSON ===\n")
    sys.stderr.flush()
    
    # Write to stdout
    sys.stdout.write(json_output)
    sys.stdout.write("\n")
    sys.stdout.flush()
    
    sys.stderr.write("=== JSON OUTPUT COMPLETE ===\n")
    sys.stderr.flush()


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        sys.stderr.write(f"FATAL ERROR: {e}\n")
        sys.stderr.flush()
        
        # Output error as JSON anyway
        error_result = {
            "success": False,
            "error": str(e),
            "error_type": "FATAL_ERROR"
        }
        sys.stdout.write(json.dumps(error_result))
        sys.stdout.write("\n")
        sys.stdout.flush()
        sys.exit(1)