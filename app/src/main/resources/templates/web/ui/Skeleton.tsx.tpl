import React from 'react';
import { cn } from '@/lib/cn';

export function Skeleton({ className, ...props }: React.HTMLAttributes<HTMLDivElement>) {
  return (
    <div
      aria-hidden="true"
      className={cn('animate-shimmer rounded-[var(--radius-control)] bg-[var(--surface-subtle)]', className)}
      {...props}
    />
  );
}
