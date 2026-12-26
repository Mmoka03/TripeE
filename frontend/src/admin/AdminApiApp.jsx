import React, { useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createAdminApi } from './adminApi';
import { useAdminSession } from './useAdminSession';
import { Field } from './AdminFields';
import AdminCityBrowser from './AdminCityBrowser';
import './admin.css';
import './admin-api.css';
import './admin-session.css';

// 사진·삽화 선택 대화상자가 열린 상태에서도 그 위에서만 재시도를 허용함.
function SessionShield({ session }) {
  const dialog = useRef(null);
  useLayoutEffect(() => {
    const node = dialog.current;
    node.showModal();
    return () => node.close();
  }, []);
  return (
    <dialog
      ref={dialog}
      className="adm-session-shield"
      aria-labelledby="session-heading"
      onCancel={(event) => event.preventDefault()}
    >
      <h1 id="session-heading">로그인 상태를 다시 확인해야 해요</h1>
      {session.status === 'checking' ? (
        <p role="status">로그인 상태를 확인하고 있어요.</p>
      ) : (
        <>
          <p role="alert">{session.notice}</p>
          <p>
            작성 중인 내용은 이 창에 남아 있어요. 같은 관리자 계정으로 확인되면 이어서 작업할 수
            있어요.
          </p>
          <button type="button" className="adm-primary" onClick={session.retry}>
            다시 시도
          </button>
        </>
      )}
    </dialog>
  );
}

function LoginForm({ session }) {
  const [loginId, setLoginId] = useState('');
  const [password, setPassword] = useState('');
  return (
    <main className="adm-login">
      <section>
        <span className="adm-eyebrow">TRIPEE ADMIN</span>
        <h1>
          여행의 정보를
          <br />
          함께 관리해요.
        </h1>
        <p>
          관리자 계정으로 로그인하고
          <br />
          등록된 도시와 공개 상태를 확인하세요.
        </p>
        <a href="/">지도로 돌아가기 →</a>
      </section>
      <form
        className="adm-card"
        onSubmit={(event) => {
          event.preventDefault();
          session.login(loginId.trim(), password);
          setPassword('');
        }}
      >
        <h2>관리자 로그인</h2>
        <Field label="아이디">
          <input
            name="username"
            autoComplete="username"
            value={loginId}
            onChange={(event) => setLoginId(event.target.value)}
            required
            maxLength={64}
            disabled={session.busy}
            autoCapitalize="none"
            spellCheck={false}
          />
        </Field>
        <Field label="비밀번호">
          <input
            name="password"
            type="password"
            autoComplete="current-password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            required
            maxLength={1024}
            disabled={session.busy}
          />
        </Field>
        {session.notice && (
          <p className="adm-message error" role="alert">
            {session.notice}
          </p>
        )}
        <button className="adm-primary" type="submit" disabled={session.busy}>
          {session.busy ? '로그인 중…' : '로그인'}
        </button>
        <small className="adm-hint">관리자가 발급한 계정으로 로그인할 수 있어요.</small>
      </form>
    </main>
  );
}

export default function AdminApiApp() {
  const api = useMemo(() => createAdminApi(), []);
  const session = useAdminSession(api);
  const [homeRequest, setHomeRequest] = useState(0);
  const leaveGuard = useRef(() => true);
  const onGuardChange = useCallback((guard) => {
    leaveGuard.current = guard;
  }, []);
  const shielded = session.status === 'checking' || session.status === 'error';
  return (
    <div className="admin-app admin-api-app">
      {session.session ? (
        shielded && <SessionShield session={session} />
      ) : session.status === 'checking' ? (
        <main className="adm-api-status">
          <p role="status">로그인 상태를 확인하고 있어요.</p>
        </main>
      ) : session.status === 'error' ? (
        <main className="adm-api-status">
          <h1>관리자 화면에 연결하지 못했어요</h1>
          <p role="alert">{session.notice}</p>
          <button onClick={session.retry}>다시 시도</button>
          <a href="/">지도로 돌아가기</a>
        </main>
      ) : (
        <LoginForm session={session} />
      )}
      {session.session && (
        <div className={shielded ? 'adm-session-hidden' : undefined} inert={shielded}>
          <header className="adm-header">
            <a
              className="adm-logo"
              href="/admin"
              aria-label="관리자 도시 목록으로"
              onClick={async (event) => {
                event.preventDefault();
                if (await leaveGuard.current()) setHomeRequest((value) => value + 1);
              }}
            >
              TripeE <span>관리자</span>
            </a>
            <div className="adm-account">
              <a className="adm-api-link" href="/" target="_blank" rel="noopener noreferrer">
                지도 보기 ↗
              </a>
              <span>{session.session.admin.displayName}</span>
              <button
                disabled={session.busy}
                onClick={async () => {
                  if (await leaveGuard.current()) session.logout();
                }}
              >
                {session.busy ? '로그아웃 중…' : '로그아웃'}
              </button>
            </div>
          </header>
          <main className="adm-main">
            {!shielded && session.notice && (
              <p className="adm-message error" role="alert">
                {session.notice}
              </p>
            )}
            {session.status === 'logging-out' ? (
              <p role="status">로그아웃하고 있어요.</p>
            ) : (
              <AdminCityBrowser
                key={session.session.admin.id}
                api={api}
                onUnauthorized={session.onUnauthorized}
                adminId={session.session.admin.id}
                onGuardChange={onGuardChange}
                homeRequest={homeRequest}
              />
            )}
          </main>
        </div>
      )}
    </div>
  );
}
