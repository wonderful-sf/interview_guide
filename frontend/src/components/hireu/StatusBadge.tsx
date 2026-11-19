import type { ReactNode } from 'react';

export default function StatusBadge({ active, children }: { active: boolean; children: ReactNode }) {
  return (
    <span className={`inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-2.5 py-1 text-xs font-medium ${active
      ? 'bg-emerald-50 text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200'
      : 'bg-slate-100 text-slate-700 dark:bg-slate-700 dark:text-slate-200'}`}>
      <span aria-hidden="true" className={`size-1.5 rounded-full ${active ? 'bg-emerald-600 dark:bg-emerald-400' : 'bg-slate-500 dark:bg-slate-400'}`} />
      {children}
    </span>
  );
}
