// 统一日志：console 前缀 [lancam]，级别由 LANCAM_LOG=debug/info/warn/error 控制（默认 info）。

export type LogLevel = 'debug' | 'info' | 'warn' | 'error';

const ORDER: Record<LogLevel, number> = { debug: 0, info: 1, warn: 2, error: 3 };
const LEVELS: LogLevel[] = ['debug', 'info', 'warn', 'error'];

let current: LogLevel = parseLevel(process.env.LANCAM_LOG);

function parseLevel(raw: string | undefined): LogLevel {
  const v = (raw ?? '').trim().toLowerCase();
  return (LEVELS as string[]).includes(v) ? (v as LogLevel) : 'info';
}

/** 运行时调整日志级别（startServer 注入用） */
export function setLogLevel(level: LogLevel): void {
  current = level;
}

export function getLogLevel(): LogLevel {
  return current;
}

function emit(level: LogLevel, args: unknown[]): void {
  if (ORDER[level] < ORDER[current]) return;
  // debug/info → log；warn → warn；error → error
  const fn = level === 'error' ? console.error : level === 'warn' ? console.warn : console.log;
  fn(`[lancam]`, ...args);
}

export const log = {
  debug: (...args: unknown[]) => emit('debug', args),
  info: (...args: unknown[]) => emit('info', args),
  warn: (...args: unknown[]) => emit('warn', args),
  error: (...args: unknown[]) => emit('error', args),
};
