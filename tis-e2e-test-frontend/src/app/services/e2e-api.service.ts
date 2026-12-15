import { HttpClient } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { Observable, Subject, defer, forkJoin } from 'rxjs';
import { switchMap, share, takeWhile } from 'rxjs/operators';
import { RunEvent } from './event-model';

/**
 * 数据层：REST 全量回放 + WS 增量 tail（Node 中间层 3100）。
 * WS 在 runFinished 后自动停。
 */
@Injectable({ providedIn: 'root' })
export class E2eApiService {
  constructor(private http: HttpClient) { }

  listRuns(): Observable<string[]> {
    return this.http.get<{ runs: string[] }>('http://localhost:3100/api/runs').pipe(
      switchMap((r) => [r.runs]),
    );
  }

  /** 全量回放 + 增量推送合并成一条事件流，runFinished 后 complete */
  watchRun(runId: string): Observable<RunEvent> {
    return defer(() => {
      const subject = new Subject<RunEvent>();
      const ws = new WebSocket(`ws://localhost:3100/ws/${runId}`);
      let backfill: RunEvent[] = [];
      let wsOpen = false;

      ws.onmessage = (m) => {
        if (!wsOpen) {
          // WS 先连上：后续都是增量
          wsOpen = true;
        }
        try {
          subject.next(JSON.parse(m.data));
        } catch (ignore) { }
      };
      ws.onerror = () => subject.error(new Error('ws error'));

      this.http
        .get<{ done: boolean; events: RunEvent[] }>(`http://localhost:3100/api/runs/${runId}/events`)
        .subscribe((r) => {
          // 回放先于 WS 连接完成时，WS 消息天然在后面；直接顺序发射
          for (const e of r.events) subject.next(e);
          if (r.done) {
            subject.complete();
          }
        });

      // runFinished 经 WS 到达时补一个 complete：监听 subject 订阅侧处理
      return subject.pipe(
        takeWhile((e) => e.event !== 'runFinished', true),
        share(),
      );
    });
  }
}
