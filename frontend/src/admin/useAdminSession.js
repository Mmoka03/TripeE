import { useCallback, useEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { createActivityReporter, verifiedSession, watchSessionChanges } from './sessionActivity';

export function useAdminSession(api) {
  const [state, setState] = useState({ status: 'checking', session: null, deadline: 0 });
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const epoch = useRef(0);
  const mounted = useRef(true);
  const changes = useRef(null);
  const identity = useRef(null);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      epoch.current++;
    };
  }, []);

  const accept = useCallback(
    (session, generation, restoring = false) => {
      if (!mounted.current || generation !== epoch.current) return;
      const sameAdmin = identity.current === session.admin.id;
      if (identity.current && !sameAdmin) {
        epoch.current++;
        api.resetCsrf();
      }
      identity.current = session.admin.id;
      const now = Date.now();
      setState((previous) => verifiedSession(previous, session, now));
      setNotice('');
      if (restoring && sameAdmin) window.dispatchEvent(new Event('tripee:session-restored'));
    },
    [api],
  );

  const requireLogin = useCallback((message = '') => {
    epoch.current++;
    identity.current = null;
    setState({ status: 'anonymous', session: null, deadline: 0 });
    setNotice(message);
    setBusy(false);
  }, []);

  const check = useCallback(
    async (signal, initial = false, restoring = false) => {
      const generation = epoch.current;
      try {
        const session = await api.session(signal);
        if (!signal?.aborted) accept(session, generation, restoring);
      } catch (error) {
        if (signal?.aborted || !mounted.current || generation !== epoch.current) return;
        if (error.status === 401) requireLogin(initial ? '' : error.message);
        else {
          // 일시적인 조회 실패에는 편집기를 유지하고 인증을 다시 확인할 때까지 가림.
          epoch.current++;
          setState((previous) => ({ ...previous, status: 'error' }));
          setNotice(error.message);
        }
      }
    },
    [api, accept, requireLogin],
  );

  useEffect(() => {
    const controller = new AbortController();
    changes.current = watchSessionChanges(() => {
      // 새 로그인은 같은 계정이라도 별도 세션임. 이전 입력과 늦게 도착한 응답을 폐기함.
      epoch.current++;
      identity.current = null;
      api.resetCsrf();
      flushSync(() => {
        setState({ status: 'checking', session: null, deadline: 0 });
        setBusy(false);
        setNotice('');
      });
      check(controller.signal, true);
    });
    check(controller.signal, true);
    return () => {
      changes.current.close();
      changes.current = null;
      controller.abort();
    };
  }, [api, check]);

  useEffect(() => {
    if (state.status !== 'authenticated') return;
    const controller = new AbortController();
    const generation = epoch.current;
    const reporter = createActivityReporter(async (event) => {
      if (generation !== epoch.current) return;
      try {
        const session = await api.activity(event, controller.signal);
        if (!controller.signal.aborted) accept(session, generation);
      } catch (error) {
        if (controller.signal.aborted || generation !== epoch.current) return;
        if (error.status === 401) requireLogin(error.message);
        else setNotice(`활동 상태를 확인하지 못했어요. ${error.message}`);
      }
    });
    function activity(event) {
      if (!event.isTrusted) return;
      reporter.report(event.type === 'click' ? 'CLICK' : 'INPUT');
    }
    let checking = false;
    const visible = async () => {
      if (document.visibilityState !== 'visible' || checking || generation !== epoch.current)
        return;
      checking = true;
      try {
        await check(controller.signal);
      } finally {
        checking = false;
      }
    };
    document.addEventListener('click', activity);
    document.addEventListener('input', activity);
    document.addEventListener('keydown', activity);
    document.addEventListener('visibilitychange', visible);
    window.addEventListener('focus', visible);
    return () => {
      controller.abort();
      reporter.dispose();
      document.removeEventListener('click', activity);
      document.removeEventListener('input', activity);
      document.removeEventListener('keydown', activity);
      document.removeEventListener('visibilitychange', visible);
      window.removeEventListener('focus', visible);
    };
  }, [api, state.status, state.session?.admin.id, accept, check, requireLogin]);

  useEffect(() => {
    if (state.status !== 'authenticated') return;
    const controller = new AbortController();
    // PC의 시계 오차를 피하기 위해 서버가 반환한 남은 시간을 사용함.
    const timer = setTimeout(
      () => check(controller.signal),
      Math.max(0, state.deadline - Date.now()) + 100,
    );
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [state.status, state.deadline, check]);

  async function login(loginId, password) {
    const generation = ++epoch.current;
    setBusy(true);
    setNotice('');
    try {
      const session = await api.login(loginId, password);
      changes.current?.notify();
      accept(session, generation);
    } catch (error) {
      if (mounted.current && generation === epoch.current) setNotice(error.message);
    } finally {
      if (mounted.current && generation === epoch.current) setBusy(false);
    }
  }

  async function logout() {
    const generation = ++epoch.current;
    // 로그아웃과 활동 요청이 동시에 실행되지 않도록 활동 수집부터 중단함.
    setState((value) => ({ ...value, status: 'logging-out' }));
    setBusy(true);
    setNotice('');
    try {
      await api.logout();
      changes.current?.notify();
      if (mounted.current && generation === epoch.current) requireLogin();
    } catch (error) {
      if (!mounted.current || generation !== epoch.current) return;
      if (error.status === 401) requireLogin();
      else {
        setState((value) => ({ ...value, status: 'authenticated' }));
        setNotice(`로그아웃을 완료하지 못했어요. ${error.message}`);
      }
    } finally {
      if (mounted.current) setBusy(false);
    }
  }

  const onUnauthorized = useCallback((error) => requireLogin(error.message), [requireLogin]);
  const retry = () => {
    setState((previous) => ({ ...previous, status: 'checking' }));
    check(undefined, false, true);
  };
  return { ...state, notice, busy, login, logout, retry, onUnauthorized };
}
