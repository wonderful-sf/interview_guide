export const CSRF_HEADER = 'X-CSRF-TOKEN';
export const SESSION_EXPIRED = 'hireu:session-expired';
let csrfToken: string | null = null;

export function setCsrfToken(token: string | null) {
  csrfToken = token;
}

export function csrfFor(method = 'GET') {
  return /^(GET|HEAD|OPTIONS|TRACE)$/i.test(method) ? null : csrfToken;
}

export function notifySessionExpired() {
  window.dispatchEvent(new Event(SESSION_EXPIRED));
}
