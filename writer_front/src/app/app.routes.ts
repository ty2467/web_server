import { Routes } from '@angular/router';
import { IngestComponent } from './ingest/ingest.component';
import { DashboardComponent } from './dashboard/dashboard.component';
import { CommentsAdminComponent } from './comments/comments-admin.component';

export const routes: Routes = [

  // { path: 'login', component: LoginComponent },
  { path: 'ingest', component: IngestComponent },
  { path: 'dashboard', component: DashboardComponent },
  { path: 'dashboard/:id/comments', component: CommentsAdminComponent },
  { path: '', redirectTo: '/ingest', pathMatch: 'full' } // Default to login
];
