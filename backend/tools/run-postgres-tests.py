import json
import os
import secrets
import subprocess
import time
from pathlib import Path

root = Path(__file__).resolve().parents[2]
name = "tripee-tests-" + secrets.token_hex(5)
admin_password = secrets.token_hex(24)
app_password = secrets.token_hex(24)

# 실행할 명령과 환경·입출력 옵션을 받고 완료 결과를 반환함. 종료 코드가 0이 아니면 예외로 후속 단계를 중단함.
def run(args, **kwargs):
    return subprocess.run(args, check=True, text=True, **kwargs)

try:
    # 실행마다 임시 컨테이너와 로컬 포트를 할당해 개발 DB와 분리함.
    run(["docker", "run", "-d", "--name", name, "--rm", "-p", "127.0.0.1::5432",
         "-e", "POSTGRES_PASSWORD", "-e", "POSTGRES_DB=tripee",
         "postgres:18.6-trixie"], stdout=subprocess.DEVNULL,
        env=os.environ | {"POSTGRES_PASSWORD": admin_password})
    # 컨테이너 기동과 DB 접속 가능 시점이 달라 준비 상태를 확인하고 Flyway 연결 재시도도 허용함.
    for attempt in range(60):
        if subprocess.run(["docker", "exec", name, "pg_isready", "-U", "postgres"],
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
            break
        time.sleep(1)
    # 관리자 계정으로 마이그레이션과 권한 설정을 마친 뒤 테스트에는 앱 계정만 전달함.
    run(["docker", "run", "--rm", "--platform", "linux/amd64", "--network", f"container:{name}",
         "-v", f"{root / 'backend/db/migrations'}:/flyway/sql:ro",
         "-e", "FLYWAY_PASSWORD", "redgate/flyway:12.4.0",
         "-url=jdbc:postgresql://127.0.0.1:5432/tripee", "-user=postgres", "-schemas=tripee",
         "-validateMigrationNaming=true", "-placeholderReplacement=false", "-connectRetries=10",
         "migrate", "validate"], env=os.environ | {"FLYWAY_PASSWORD": admin_password})
    run(["docker", "exec", "-i", "-e", "TRIPEE_DB_PASSWORD", name,
         "psql", "-U", "postgres", "-d", "tripee", "-v", "ON_ERROR_STOP=1", "-1"],
        input=(root / "infra/provision-backend.sql").read_text(), stdout=subprocess.DEVNULL,
        env=os.environ | {"TRIPEE_DB_PASSWORD": app_password})
    # 테스트 요청에서 참조할 관리자와 도시를 만들고 다음 도시 ID가 기존 행과 겹치지 않도록 시퀀스를 맞춤.
    seed = """
        INSERT INTO tripee.admin_account(id,login_id,password_hash,display_name) OVERRIDING SYSTEM VALUE
          VALUES (1,'test-a','test-placeholder','A'),(2,'test-b','test-placeholder','B');
        INSERT INTO tripee.country(id,code,name_ko,name_en) OVERRIDING SYSTEM VALUE VALUES (1,'JP','일본','Japan');
        INSERT INTO tripee.tag(code,label_ko,label_en) VALUES ('HISTORY','역사','History');
        INSERT INTO tripee.city(id,country_id) OVERRIDING SYSTEM VALUE VALUES (1,1);
        SELECT setval(pg_get_serial_sequence('tripee.city','id'), 1, true);
    """
    run(["docker", "exec", "-i", name, "psql", "-U", "postgres", "-d", "tripee", "-v", "ON_ERROR_STOP=1"],
        input=seed, stdout=subprocess.DEVNULL)
    # Docker가 배정한 임시 포트를 읽어 Gradle 테스트의 DB 연결 설정으로 전달함.
    inspect = json.loads(subprocess.check_output(["docker", "inspect", name], text=True))
    port = inspect[0]["NetworkSettings"]["Ports"]["5432/tcp"][0]["HostPort"]
    env = os.environ | {"POSTGRES_HOST_PORT": port, "TRIPEE_DB_PASSWORD": app_password,
                        "TRIPEE_TEST_ISOLATED_DB": "true", "TRIPEE_TEST_CITY_ID": "1"}
    run(["./gradlew", "postgresTest", "--offline"], cwd=root / "backend", env=env)
finally:
    # 초기화나 테스트가 실패해도 이번 실행에서 만든 컨테이너의 종료를 시도함.
    subprocess.run(["docker", "stop", name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
