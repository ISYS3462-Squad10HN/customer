import type { ReactNode } from 'react';

export function FieldShell({
  id,
  label,
  hint,
  error,
  children,
}: {
  id: string;
  label: string;
  hint?: string;
  error?: string;
  children: ReactNode;
}) {
  return (
    <div className="registration__field">
      <label htmlFor={id}>{label}</label>
      {hint && (
        <p className="registration__hint" id={id + '-hint'}>
          {hint}
        </p>
      )}
      {children}
      {error && (
        <p className="registration__error" id={id + '-error'}>
          {error}
        </p>
      )}
    </div>
  );
}

export function describedBy(id: string, hint?: string, error?: string) {
  const ids = [hint && id + '-hint', error && id + '-error'].filter(Boolean);
  return ids.length > 0 ? ids.join(' ') : undefined;
}
