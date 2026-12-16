/** A bad filter and an expired PMS continuation are both HTTP 400. */
export async function badRequest(response: Response, paging: boolean) {
  if (paging) {
    const error: unknown = await response.json().catch(() => null);
    if (
      error &&
      typeof error === 'object' &&
      'code' in error &&
      error.code === 'INVALID_CURSOR'
    ) {
      return { kind: 'expired' } as const;
    }
  }
  return { kind: 'invalid' } as const;
}
