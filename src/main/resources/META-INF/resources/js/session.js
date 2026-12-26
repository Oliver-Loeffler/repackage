/**
 * The server answers every request with 401 after the session has ended. The page must not be left then, because it would
 * lose its contents.
 *
 * @param response of fetch, or a finished XMLHttpRequest
 */
export function isLoggedIn(response) {
  const loggedIn = response.status !== 401;
  document.getElementById('session-ended').hidden = loggedIn;
  return loggedIn;
}

export const SESSION_ENDED = 'Your session has ended';
