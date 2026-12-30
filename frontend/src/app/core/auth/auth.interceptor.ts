import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';

export const AUTH_TOKEN_STORAGE_KEY = 'dicomhub_auth_token';
export const AUTH_USER_STORAGE_KEY = 'dicomhub_auth_user';
export const AUTH_EXPIRED_EVENT = 'dicomhub:auth-expired';

/**
 * Feature #10: Enterprise JWT + HttpOnly Cookie Auth Interceptor.
 * - Attaches Authorization: Bearer <jwt> and withCredentials: true on all /api/ calls.
 * - Never sends spoofable X-User-Id / X-User-Role identity headers.
 * - Broadcasts AUTH_EXPIRED_EVENT on HTTP 401 for protected API calls so the app returns cleanly to login.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const isApiRequest = req.url.startsWith('/api/') || req.url.includes('/api/v1/');
  if (!isApiRequest) {
    return next(req);
  }

  let token = '';
  if (typeof window !== 'undefined' && window.sessionStorage) {
    try {
      token = window.sessionStorage.getItem(AUTH_TOKEN_STORAGE_KEY) || '';
    } catch {
      token = '';
    }
  }

  const headers: Record<string, string> = {};
  if (token && !req.headers.has('Authorization')) {
    headers['Authorization'] = `Bearer ${token}`;
  }

  const cloned = req.clone({
    withCredentials: true,
    setHeaders: headers
  });

  const isAuthEndpoint =
    req.url.includes('/api/v1/auth/login') ||
    req.url.includes('/api/v1/auth/logout') ||
    req.url.includes('/api/v1/auth/change-password') ||
    req.url.includes('/api/v1/auth/config') ||
    req.url.includes('/api/v1/auth/me');

  return next(cloned).pipe(
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && err.status === 401 && !isAuthEndpoint) {
        if (typeof window !== 'undefined') {
          try {
            window.sessionStorage.removeItem(AUTH_TOKEN_STORAGE_KEY);
            window.sessionStorage.removeItem(AUTH_USER_STORAGE_KEY);
          } catch {}
          window.dispatchEvent(new CustomEvent(AUTH_EXPIRED_EVENT, { detail: { url: req.url } }));
        }
      }
      return throwError(() => err);
    })
  );
};
