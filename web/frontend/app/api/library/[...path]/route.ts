import { cookies } from 'next/headers';
import { API_URL, SESSION_COOKIE } from '@/lib/api';

const ALLOWED = new Set(['state', 'key-check', 'salt', 'blobs', 'records', 'changes']);

function sameHost(origin: string, host: string | null): boolean {
  try { return new URL(origin).host === host; } catch { return false; }
}

async function proxy(request: Request, path: string[], method: string) {
  if (!path.length || !ALLOWED.has(path[0])) return new Response('not found', { status: 404 });
  const header = request.headers.get('authorization');
  const token = header?.startsWith('Bearer ') ? header.slice(7) : (await cookies()).get(SESSION_COOKIE)?.value;
  if (!token) return new Response('unauthorized', { status: 401 });
  // SameSite=Strict covers cross-site; this also refuses a cross-origin POST from another same-site host.
  const origin = request.headers.get('origin');
  if (method !== 'GET' && method !== 'HEAD' && origin && !sameHost(origin, request.headers.get('host'))) return new Response('forbidden', { status: 403 });
  const url = new URL(request.url);
  const target = `${API_URL}/api/library/${path.map(encodeURIComponent).join('/')}${url.search}`;
  const body = method === 'GET' || method === 'HEAD' ? undefined : await request.arrayBuffer();
  const response = await fetch(target, {
    method,
    headers: {
      authorization: `Bearer ${token}`,
      // nginx's visitor address, so the API throttles per visitor and not for all proxied calls at once.
      'x-real-ip': request.headers.get('x-real-ip') ?? '',
      ...(body && body.byteLength ? { 'content-type': request.headers.get('content-type') ?? 'application/json' } : {}),
    },
    body,
    cache: 'no-store',
  });
  return new Response(await response.arrayBuffer(), {
    status: response.status,
    headers: { 'content-type': response.headers.get('content-type') ?? 'application/json', 'cache-control': 'no-store', ...(response.headers.get('retry-after') ? { 'retry-after': response.headers.get('retry-after')! } : {}) },
  });
}

export async function GET(request: Request, ctx: { params: Promise<{ path: string[] }> }) {
  return proxy(request, (await ctx.params).path, 'GET');
}

export async function POST(request: Request, ctx: { params: Promise<{ path: string[] }> }) {
  return proxy(request, (await ctx.params).path, 'POST');
}
