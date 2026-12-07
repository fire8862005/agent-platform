\set ON_ERROR_STOP on
BEGIN;
-- 密码由初始化脚本通过 stdin 传入；已有角色不自动改密。
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'app_user', convert_from(decode(:'app_password_b64', 'base64'), 'UTF8'))
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'app_user')\gexec
GRANT CONNECT ON DATABASE :"DBNAME" TO :"app_user";
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
GRANT USAGE ON SCHEMA public TO :"app_user";
CREATE SCHEMA IF NOT EXISTS mds_audit AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS mds_conversation AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS mds_knowledge AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS agent_task AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS booking_demo AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS context_memory AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS context_knowledge AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS support_conversation AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS booking_cli_task AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS booking_cli_airline AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS booking_run_task AUTHORIZATION :"app_user";
CREATE SCHEMA IF NOT EXISTS booking_run_airline AUTHORIZATION :"app_user";
COMMIT;
