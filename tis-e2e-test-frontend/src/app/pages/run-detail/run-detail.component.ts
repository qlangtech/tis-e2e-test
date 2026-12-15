import { Component, OnInit, OnDestroy } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { Subscription } from 'rxjs';
import { NzTagModule } from 'ng-zorro-antd/tag';
import { NzCardModule } from 'ng-zorro-antd/card';
import { NzStepsModule } from 'ng-zorro-antd/steps';
import { NzTableModule } from 'ng-zorro-antd/table';
import { NzIconModule } from 'ng-zorro-antd/icon';
import { NzSpinModule } from 'ng-zorro-antd/spin';
import { E2eApiService } from '../../services/e2e-api.service';
import { RunEvent, CaseView, foldEvents } from '../../services/event-model';

const SERVER = 'http://localhost:3100';

@Component({
  selector: 'app-run-detail',
  standalone: true,
  imports: [NzTagModule, NzCardModule, NzStepsModule, NzTableModule, NzIconModule, NzSpinModule],
  template: `
    <div class="wrap">
      <h2>
        Run {{ runId }}
        @if (view.runDone) {
          <nz-tag nzColor="green">已完成</nz-tag>
        } @else {
          <nz-tag nzColor="blue">进行中</nz-tag>
        }
      </h2>
      @if (view.passed + view.failed > 0) {
        <p>
          通过 <b class="ok">{{ view.passed }}</b> / 失败 <b class="bad">{{ view.failed }}</b>
        </p>
      }

      @for (c of view.cases; track c.caseId) {
        <nz-card [nzTitle]="c.title" [nzExtra]="extra">
          <ng-template #extra>
            @switch (c.state) {
              @case ('running') { <nz-tag nzColor="blue">进行中</nz-tag> }
              @case ('passed') { <nz-tag nzColor="green">通过</nz-tag> }
              @case ('failed') { <nz-tag nzColor="red">失败</nz-tag> }
            }
          </ng-template>

          <!-- step 时间线 -->
          <div class="steps">
            @for (s of c.steps; track $index) {
              <div class="step" [class.failed]="s.state === 'failed'" [class.passed]="s.state === 'passed'"
                [class.running]="s.state === 'running'">
                <div class="step-name">{{ s.step }}</div>
                <div class="step-state">
                  @switch (s.state) {
                    @case ('running') { ⏳ }
                    @case ('passed') { ✅ }
                    @case ('failed') { ❌ }
                  }
                </div>
                @if (s.phenomenon) {
                  <div class="phenomenon">{{ s.phenomenon }}</div>
                }
                @if (s.screenshot) {
                  <div class="shot">
                    <img [src]="screenshotUrl(c.caseId, s.screenshot)" (click)="preview(s.screenshot)" loading="lazy" />
                  </div>
                }
              </div>
            }
          </div>

          <!-- assert 结果（JDBC 比对） -->
          @for (a of c.asserts; track $index) {
            @if (a.type === 'jdbc') {
              <div class="assert" [class.bad]="!a.passed && a.diffRows! > 0">
                <b>JDBC 比对</b>
                @if (a.error) {
                  <span class="bad">异常：{{ a.error }}</span>
                } @else {
                  <span>
                    源 {{ a.sourceTable }} {{ a.sourceRows }} 行 ↔ 目标 {{ a.targetTable }} {{ a.targetRows }} 行，
                    差异 <b [class.bad]="a.diffRows! > 0">{{ a.diffRows }}</b> 行
                    @if (a.diffRows === 0) { ✅ }
                  </span>
                }
                @if (a.diffSamples?.length) {
                  <table class="samples">
                    <tr><th>key</th><th>列</th><th>源</th><th>目标</th></tr>
                    @for (smp of a.diffSamples; track $index) {
                      <tr>
                        <td>{{ smp.key }}</td>
                        <td>{{ smp.col }}</td>
                        <td class="mono">{{ smp.source }}</td>
                        <td class="mono">{{ smp.target }}</td>
                      </tr>
                    }
                  </table>
                }
              </div>
            } @else if (a.type === 'ui') {
              <div class="assert" [class.bad]="!a.passed">
                <b>UI 断言</b> {{ a.expect }} → {{ a.actual }}
                @if (a.passed) { ✅ } @else { ❌ }
              </div>
            }
          }
        </nz-card>
      }

      @if (!view.runDone && view.cases.length === 0) {
        <nz-spin></nz-spin>
      }
    </div>

    <!-- 截图大图 -->
    @if (previewFile) {
      <div class="overlay" (click)="previewFile = null">
        <img [src]="previewFile" />
      </div>
    }
  `,
  styles: [
    `
      .wrap { padding: 24px; max-width: 1100px; margin: 0 auto; }
      .ok { color: #52c41a; }
      .bad { color: #f5222d; }
      .steps { display: flex; flex-wrap: wrap; gap: 12px; }
      .step {
        border: 1px solid #e8e8e8; border-radius: 6px; padding: 8px 12px;
        min-width: 120px; max-width: 320px;
      }
      .step.passed { border-color: #b7eb8f; background: #f6ffed; }
      .step.failed { border-color: #ffccc7; background: #fff1f0; }
      .step.running { border-color: #91caff; background: #e6f4ff; }
      .step-name { font-weight: 600; }
      .phenomenon { font-size: 12px; color: #f5222d; word-break: break-all; white-space: pre-wrap; max-height: 120px; overflow: auto; }
      .shot img { max-width: 300px; cursor: zoom-in; border-radius: 4px; margin-top: 6px; }
      .assert { margin-top: 12px; padding: 8px 12px; background: #fafafa; border-radius: 4px; }
      .assert.bad { background: #fff1f0; }
      .samples { width: 100%; font-size: 12px; margin-top: 6px; border-collapse: collapse; }
      .samples th, .samples td { border: 1px solid #eee; padding: 2px 6px; text-align: left; }
      .mono { font-family: monospace; word-break: break-all; max-width: 380px; }
      .overlay {
        position: fixed; inset: 0; background: rgba(0,0,0,.72); z-index: 1000;
        display: flex; align-items: center; justify-content: center; cursor: zoom-out;
      }
      .overlay img { max-width: 94vw; max-height: 94vh; }
    `,
  ],
})
export class RunDetailComponent implements OnInit, OnDestroy {
  runId = '';
  view: ReturnType<typeof foldEvents> = foldEvents([]);
  previewFile: string | null = null;
  private sub?: Subscription;

  constructor(private route: ActivatedRoute, private api: E2eApiService) { }

  ngOnInit(): void {
    this.runId = this.route.snapshot.paramMap.get('id') || '';
    this.sub = this.api.watchRun(this.runId).subscribe({
      next: (e: RunEvent) => {
        // 每条事件到达都重折叠（事件量小，简单可靠）
        this.pending.push(e);
        this.view = foldEvents(this.pending);
      },
      complete: () => { this.live = false; },
    });
  }
  private pending: RunEvent[] = [];
  private live = true;

  screenshotUrl(caseId: string, file: string): string {
    return `${SERVER}/screenshots/${this.runId}/${file}`;
  }
  preview(file: string): void {
    // screenshot 字段存的是文件名；详情页统一从 run 的 screenshots 目录取
    this.previewFile = this.screenshotUrl('', file);
  }

  ngOnDestroy(): void {
    this.sub?.unsubscribe();
  }
}
