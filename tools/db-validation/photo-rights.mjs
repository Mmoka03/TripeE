import assert from 'node:assert/strict';

export function checkPhotoRights(db, accept, reject, readDetail) {
  const asApp = 'SET LOCAL ROLE tripee_backend;';
  const link =
    'INSERT INTO revision_photo(revision_id,photo_asset_id,display_order) VALUES(102,3,1)';
  const evidence = `INSERT INTO photo_rights_evidence
    (city_ref_id, photo_ref_id, checked_by, rights_snapshot, evidence_key) VALUES`;
  const published = `${asApp}
    UPDATE city_revision SET published_at=now(),published_by=1,safety_revision_at_publish_id=201 WHERE id=101;
    UPDATE city SET draft_revision_id=NULL,published_revision_id=101,visibility='PUBLIC' WHERE id=1;
    ${evidence} (1,1,1,'{"title":"A"}','evidence/a'),(1,1,2,'{}',NULL),(1,2,1,'{}',NULL);`;
  const block = 'UPDATE photo_asset SET blocked_at=now(),rights_checked_at=NULL WHERE id=1;';
  const review = 'UPDATE photo_asset SET rights_checked_at=now() WHERE id=1;';
  const release = 'UPDATE photo_asset SET blocked_at=NULL WHERE id=1;';
  const endTimes = async () =>
    (
      await db.query(
        `SELECT last_public_end_at::text AS ended FROM photo_rights_evidence ORDER BY id`,
      )
    ).rows.map((row) => row.ended);

  accept(
    '앱 계정은 직접 촬영 등록·중복 해시 안내용 저장과 파일 키 조회 가능',
    `
    ${asApp}
    INSERT INTO photo_asset(city_id,storage_key,large_key,original_key,original_sha256,
      source_kind,creator_name,usage_note,rights_checked_at)
    SELECT 1,'panel/'||n,'large/'||n,'originals/'||n,repeat('a',64),'SELF','A','직접 촬영',now()
    FROM generate_series(1,2) n`,
    async () => {
      const { rows } = await db.query(`SELECT original_key,large_key FROM photo_asset
      WHERE original_sha256=repeat('a',64) AND uploaded_at IS NOT NULL AND first_linked_at IS NULL
        AND source_url IS NULL AND rights_version=1 ORDER BY original_key`);
      assert.deepEqual(rows, [
        { original_key: 'originals/1', large_key: 'large/1' },
        { original_key: 'originals/2', large_key: 'large/2' },
      ]);
    },
  );
  accept('최초 연결 시각은 초안 재저장·제외 후에도 유지', `${asApp} ${link}`, async () => {
    const readTime = async () =>
      (await db.query('SELECT first_linked_at::text AS linked FROM photo_asset WHERE id=3')).rows[0]
        .linked;
    const first = await readTime();
    assert.ok(first);
    await db.exec(`DELETE FROM revision_photo WHERE photo_asset_id=3; ${link};
      DELETE FROM revision_photo WHERE photo_asset_id=3`);
    assert.equal(await readTime(), first);
  });
  accept(
    '기존 사진 연결 교체 시 새 자산의 최초 연결도 기록',
    `
    INSERT INTO photo_asset(city_id,storage_key,source_url) VALUES (1,'replacement','https://example.org/new');
    UPDATE revision_photo SET photo_asset_id=(SELECT id FROM photo_asset WHERE storage_key='replacement') WHERE id=1`,
    async () => {
      const { rows } = await db.query(
        "SELECT first_linked_at FROM photo_asset WHERE storage_key='replacement'",
      );
      assert.ok(rows[0].first_linked_at);
    },
  );
  accept(
    '앱 계정으로 초점 경곗값 저장 및 조회',
    `${asApp}
    INSERT INTO revision_photo(revision_id,photo_asset_id,display_order,focus_x,focus_y)
    VALUES (102,3,1,0,100)`,
    async () => {
      assert.deepEqual(
        (await db.query('SELECT focus_x,focus_y FROM revision_photo WHERE revision_id=102')).rows,
        [{ focus_x: 0, focus_y: 100 }],
      );
    },
  );
  for (const axis of ['x', 'y']) {
    for (const value of [-1, 101]) {
      reject(
        `초점 ${axis} 범위 밖 ${value} 거부`,
        `UPDATE revision_photo SET focus_${axis}=${value} WHERE id=1`,
        '23514',
        `ck_photo_focus_${axis}`,
      );
    }
    reject(
      `초점 ${axis} NULL 거부`,
      `UPDATE revision_photo SET focus_${axis}=NULL WHERE id=1`,
      '23502',
    );
  }
  for (const [field, value] of [
    ['original_key', "' '"],
    ['large_key', "' '"],
    ['work_title', "' '"],
    ['source_kind', "'CC_BY_SA'"],
    ['original_sha256', "repeat('a',63)"],
    ['original_sha256', "repeat('A',64)"],
    ['rights_version', '0'],
  ]) {
    reject(
      `사진 ${field} 잘못된 값 ${value} 거부`,
      `UPDATE photo_asset SET ${field}=${value} WHERE id=1`,
      '23514',
      'ck_photo_' + field,
    );
  }
  for (const key of ['original_key', 'large_key']) {
    reject(
      `사진 ${key} 중복 거부`,
      `UPDATE photo_asset SET ${key}='duplicate' WHERE id IN (1,2)`,
      '23505',
      'uq_photo_' + key,
    );
  }
  for (const kind of ['CC0', 'CC_BY']) {
    accept(`${kind} 원문 주소 유지`, `UPDATE photo_asset SET source_kind='${kind}' WHERE id=1`);
    reject(
      `${kind} 원문 주소 누락`,
      `UPDATE photo_asset SET source_kind='${kind}',source_url=NULL WHERE id=1`,
      '23514',
      'ck_photo_source_details',
    );
  }
  reject(
    '구형 자료의 출처 유형과 원문 주소 동시 누락 거부',
    'UPDATE photo_asset SET source_url=NULL WHERE id=1',
    '23514',
    'ck_photo_source_details',
  );
  reject(
    '외부 출처의 기존 URL 형식 제약 유지',
    "UPDATE photo_asset SET source_kind='CC0',source_url='file:///photo' WHERE id=1",
    '23514',
    'ck_photo_source_url',
  );
  for (const missing of ['original_key', 'creator_name', 'usage_note']) {
    reject(
      `직접 촬영 ${missing} 누락`,
      `UPDATE photo_asset SET source_kind='SELF',original_key='original',
      creator_name='A',usage_note='직접 촬영',source_url=NULL WHERE id=1;
      UPDATE photo_asset SET ${missing}=NULL WHERE id=1`,
      '23514',
      'ck_photo_source_details',
    );
  }

  reject(
    '증빙 JSON 배열 거부',
    `${evidence} (1,1,1,'[]',NULL)`,
    '23514',
    'ck_photo_evidence_snapshot',
  );
  reject(
    '증빙 JSON null 거부',
    `${evidence} (1,1,1,'null',NULL)`,
    '23514',
    'ck_photo_evidence_snapshot',
  );
  reject('증빙 키 공백 거부', `${evidence} (1,1,1,'{}',' ')`, '23514', 'ck_photo_evidence_key');
  reject(
    '증빙 키 중복 거부',
    `${evidence} (1,1,1,'{}','same'),(1,2,1,'{}','same')`,
    '23505',
    'uq_photo_evidence_key',
  );
  reject('증빙 확인자 FK', `${evidence} (1,1,999,'{}',NULL)`, '23503');
  reject('증빙 도시 ID 양수', `${evidence} (0,1,1,'{}',NULL)`, '23514', 'ck_photo_evidence_refs');
  reject('증빙 사진 ID 양수', `${evidence} (1,0,1,'{}',NULL)`, '23514', 'ck_photo_evidence_refs');
  for (const column of ['rights_snapshot', 'checked_by', 'checked_at', 'evidence_key']) {
    reject(
      `앱 계정은 증빙 ${column} 변경 불가`,
      `${asApp} UPDATE photo_rights_evidence SET ${column}=${column}`,
      '42501',
    );
  }
  reject(
    '앱 계정은 최초 연결 시각 변경 불가',
    `${asApp} UPDATE photo_asset SET first_linked_at=NULL`,
    '42501',
  );
  reject(
    '기존 테이블 단위 INSERT 권한 회수',
    `${asApp}
    INSERT INTO photo_asset(city_id,storage_key,source_url,uploaded_at)
    VALUES(1,'key','https://example.org',NULL)`,
    '42501',
  );
  accept(
    '앱 계정은 보류 중인 사진을 남기고 만료 증빙 삭제 가능',
    `${published}
    UPDATE city SET visibility='HIDDEN' WHERE id=1;
    UPDATE photo_rights_evidence SET last_public_end_at=now()-interval '2 days';
    UPDATE photo_rights_evidence SET retention_hold=true WHERE photo_ref_id=2;
    WITH removed AS (
      DELETE FROM photo_rights_evidence WHERE last_public_end_at < now()-interval '1 day'
      AND NOT retention_hold RETURNING evidence_key
    ) INSERT INTO photo_cleanup_job(storage_key) SELECT evidence_key FROM removed WHERE evidence_key IS NOT NULL`,
    async () => {
      const { rows } = await db.query(
        'SELECT photo_ref_id,checked_at IS NOT NULL AS checked,retention_hold FROM photo_rights_evidence',
      );
      assert.deepEqual(rows, [{ photo_ref_id: 2, checked: true, retention_hold: true }]);
      assert.deepEqual((await db.query('SELECT storage_key FROM photo_cleanup_job')).rows, [
        { storage_key: 'evidence/a' },
      ]);
    },
  );
  accept('공개 상세는 차단 사진만 제외하고 전체 차단 시에도 본문 유지', published, async () => {
    const original = await readDetail(1);
    assert.deepEqual(
      original.photos.map((p) => [p.assetId, p.focusX, p.focusY]),
      [
        ['1', 17, 82],
        ['2', 50, 50],
      ],
    );
    await db.exec(block + review);
    assert.deepEqual((await readDetail(1)).photos, original.photos.slice(1));
    await db.exec(release);
    assert.deepEqual((await readDetail(1)).photos, original.photos);
    await db.exec('UPDATE photo_asset SET blocked_at=now(),rights_checked_at=NULL WHERE city_id=1');
    const hidden = await readDetail(1);
    assert.deepEqual(hidden.photos, []);
    assert.equal(hidden.nameKo, '교토');
    assert.deepEqual(hidden.experiences, original.experiences);
  });
  accept(
    '한 번도 공개되지 않은 사진의 증빙은 권리 변경 시에도 종료 시각 없음',
    `${asApp}
    ${evidence} (1,1,1,'{}',NULL); ${block} ${review} ${release}`,
    async () => {
      assert.deepEqual(await endTimes(), [null]);
    },
  );
  accept(
    '사진 차단은 해당 증빙만 종료하고 재검수 중에도 유지, 재공개 시 초기화',
    published,
    async () => {
      await db.exec(block);
      const times = await endTimes();
      assert.ok(times[0]);
      assert.deepEqual(times, [times[0], times[0], null]);
      await db.exec(review);
      assert.deepEqual(await endTimes(), times);
      await db.exec(release);
      assert.deepEqual(await endTimes(), [null, null, null]);
      await db.exec('UPDATE photo_asset SET rights_checked_at=NULL WHERE id=1');
      assert.ok((await endTimes())[0]);
    },
  );
  accept(
    '비공개 도시에서 재공개해도 기존 종료 시각 유지, 도시 공개 시 초기화',
    published,
    async () => {
      await db.exec("UPDATE city SET visibility='HIDDEN' WHERE id=1");
      const times = await endTimes();
      assert.ok(times.every(Boolean));
      await db.exec(block + review + release);
      assert.deepEqual(await endTimes(), times);
      await db.exec("UPDATE city SET visibility='PUBLIC' WHERE id=1");
      assert.deepEqual(await endTimes(), [null, null, null]);
    },
  );
  accept(
    '게시본 교체 시 제외된 사진만 종료, 빠진 사진의 차단 해제로 초기화 금지',
    `${published}
    INSERT INTO city_revision(id,city_id,revision_no,name_ko,name_en,latitude,longitude,tagline,
      created_by,updated_by,published_at,published_by,safety_revision_at_publish_id)
      OVERRIDING SYSTEM VALUE VALUES(104,1,2,'교토','Kyoto',35,135,'교토',1,1,now(),1,201);
    INSERT INTO revision_photo(revision_id,photo_asset_id,display_order) VALUES(104,2,1);
    UPDATE city SET published_revision_id=104 WHERE id=1`,
    async () => {
      const times = await endTimes();
      assert.ok(times[0]);
      assert.deepEqual(times, [times[0], times[0], null]);
      await db.exec(block + review + release);
      assert.deepEqual(await endTimes(), times);
      await db.exec('UPDATE city SET published_revision_id=101 WHERE id=1');
      assert.deepEqual(await endTimes(), [null, null, null]);
    },
  );
  accept(
    '도시 삭제 후에도 차단 시각 기준과 증빙·보류 유지',
    `${published} ${block}
    UPDATE photo_rights_evidence SET retention_hold=true WHERE photo_ref_id=1`,
    async () => {
      const [blocked] = await endTimes();
      assert.ok(blocked);
      await db.exec(`UPDATE city SET visibility='HIDDEN',published_revision_id=NULL,published_safety_revision_id=NULL WHERE id=1;
      DELETE FROM city_revision WHERE city_id=1;
      DELETE FROM safety_revision WHERE city_id=1;
      DELETE FROM photo_asset WHERE city_id=1;
      DELETE FROM city WHERE id=1`);
      const times = await endTimes();
      assert.deepEqual(times, [blocked, blocked, times[2]]);
      assert.ok(times[2]);
      const { rows } = await db.query(
        'SELECT rights_snapshot,retention_hold FROM photo_rights_evidence WHERE evidence_key IS NOT NULL',
      );
      assert.deepEqual(rows, [{ rights_snapshot: { title: 'A' }, retention_hold: true }]);
    },
  );
  for (const action of ['PHOTO_CORRECT', 'PHOTO_BLOCK', 'PHOTO_REVIEW', 'PHOTO_RELEASE']) {
    const insert = `${asApp} INSERT INTO audit_event(actor_id,city_ref_id,action,before_data,after_data) VALUES(1,1,'${action}',`;
    accept(`${action} 감사 기록`, insert + "'{}','{}')");
    reject(`${action} 변경 전 누락`, insert + "NULL,'{}')", '23514', 'ck_audit_action_data');
    reject(`${action} 변경 후 누락`, insert + "'{}',NULL)", '23514', 'ck_audit_action_data');
  }
}
