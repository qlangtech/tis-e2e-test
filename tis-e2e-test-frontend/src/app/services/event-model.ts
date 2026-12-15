/** events.jsonl 事件模型（v1 格式，与 RunEventWriter 对齐） */

export type CaseStepState = 'pending' | 'running' | 'passed' | 'failed';

export interface RunEvent {
  v: number;
  ts: number;
  event:
    | 'runStarted'
    | 'caseStarted'
    | 'stepStarted'
    | 'stepPassed'
    | 'stepFailed'
    | 'caseFinished'
    | 'assertResult'
    | 'runFinished';
  runId?: string;
  totalCases?: number;
  caseId?: string;
  title?: string;
  step?: string;
  phase?: string;
  phenomenon?: string;
  screenshot?: string;
  success?: boolean;
  passed?: number;
  failed?: number;
  // assertResult
  type?: 'ui' | 'jdbc';
  expect?: string;
  actual?: string;
  sourceTable?: string;
  targetTable?: string;
  // jdbc compare payload
  passedRows?: boolean;
  sourceRows?: number;
  targetRows?: number;
  diffRows?: number;
  diffSamples?: Array<{ key: string; col?: string; source?: string; target?: string }>;
  error?: string;
}

export interface CaseView {
  caseId: string;
  title: string;
  state: CaseStepState;
  steps: Array<{ step: string; state: CaseStepState; phenomenon?: string; screenshot?: string; ts?: number }>;
  asserts: RunEvent[];
}

/** 把事件流折叠为视图模型：case 列表 + step 时间线 + assert 结果 */
export function foldEvents(events: RunEvent[]): {
  runId?: string;
  totalCases?: number;
  cases: CaseView[];
  runDone: boolean;
  passed: number;
  failed: number;
} {
  const result = {
    runId: undefined as string | undefined,
    totalCases: undefined as number | undefined,
    cases: [] as CaseView[],
    runDone: false,
    passed: 0,
    failed: 0,
  };

  let cur: CaseView | null = null;
  for (const e of events) {
    switch (e.event) {
      case 'runStarted':
        result.runId = e.runId;
        result.totalCases = e.totalCases;
        break;
      case 'caseStarted':
        cur = { caseId: e.caseId!, title: e.title || e.caseId!, state: 'running', steps: [], asserts: [] };
        result.cases.push(cur);
        break;
      case 'stepStarted':
        cur?.steps.push({ step: e.step!, state: 'running', ts: e.ts });
        break;
      case 'stepPassed':
        if (cur) {
          const s = [...cur.steps].reverse().find((x) => x.step === e.step && x.state === 'running');
          if (s) s.state = 'passed';
        }
        break;
      case 'stepFailed':
        if (cur) {
          const s = [...cur.steps].reverse().find((x) => x.step === e.step && x.state === 'running');
          if (s) {
            s.state = 'failed';
            s.phenomenon = e.phenomenon;
            s.screenshot = e.screenshot;
          } else {
            cur.steps.push({ step: e.step!, state: 'failed', phenomenon: e.phenomenon, screenshot: e.screenshot, ts: e.ts });
          }
        }
        break;
      case 'assertResult':
        cur?.asserts.push(e);
        break;
      case 'caseFinished':
        if (cur && cur.caseId === e.caseId) {
          cur.state = e.success ? 'passed' : 'failed';
        }
        break;
      case 'runFinished':
        result.runDone = true;
        result.passed = e.passed ?? 0;
        result.failed = e.failed ?? 0;
        break;
    }
  }
  return result;
}
