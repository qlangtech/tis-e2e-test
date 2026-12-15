import { ApplicationConfig } from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { registerLocaleData } from '@angular/common';
import zh from '@angular/common/locales/zh';
import { en_US, NzI18nService } from 'ng-zorro-antd/i18n';
import { provideAnimations } from '@angular/platform-browser/animations';

registerLocaleData(zh);

export const appConfig: ApplicationConfig = {
  providers: [
    provideRouter([
      { path: '', redirectTo: 'runs', pathMatch: 'full' },
      { path: 'runs', loadComponent: () => import('./pages/run-list/run-list.component').then((m) => m.RunListComponent) },
      { path: 'run/:id', loadComponent: () => import('./pages/run-detail/run-detail.component').then((m) => m.RunDetailComponent) },
    ]),
    provideHttpClient(),
    provideAnimations(),
  ],
};
