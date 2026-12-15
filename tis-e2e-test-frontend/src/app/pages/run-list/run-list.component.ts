import { Component, OnInit } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Router } from '@angular/router';
import { NzTableModule } from 'ng-zorro-antd/table';

@Component({
  selector: 'app-run-list',
  standalone: true,
  imports: [NzTableModule],
  template: `
    <div class="wrap">
      <h2>TIS E2E 测试 Runs</h2>
      <nz-table [nzData]="runs" [nzPageSize]="20">
        <thead>
          <tr>
            <th>Run ID</th>
            <th>打开</th>
          </tr>
        </thead>
        <tbody>
          @for (r of runs; track r) {
            <tr>
              <td>{{ r }}</td>
              <td><a (click)="open(r)">查看详情 →</a></td>
            </tr>
          }
        </tbody>
      </nz-table>
    </div>
  `,
  styles: [
    `
      .wrap { padding: 24px; max-width: 800px; margin: 0 auto; }
    `,
  ],
})
export class RunListComponent implements OnInit {
  runs: string[] = [];
  constructor(private http: HttpClient, private router: Router) { }
  ngOnInit(): void {
    this.http.get<{ runs: string[] }>('http://localhost:3100/api/runs').subscribe((r) => (this.runs = r.runs));
  }
  open(r: string): void {
    this.router.navigate(['/run', r]);
  }
}
