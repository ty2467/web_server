import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { ActivatedRoute, RouterLink } from '@angular/router';

/** Mirrors CommentAdminDTO / CommentAdminPage in CommentModerationController. */
interface AdminComment {
  id: number;
  body: string;
  state: 'visible' | 'hidden';
  ipHash: string;
  createdAt: string;
}

interface AdminCommentPage {
  comments: AdminComment[];
  hasMore: boolean;
  visible: number;
  hidden: number;
}

type Filter = 'all' | 'visible' | 'hidden';

@Component({
  selector: 'app-comments-admin',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './comments-admin.component.html',
  styleUrls: ['./comments-admin.component.css']
})
export class CommentsAdminComponent implements OnInit {
  private http = inject(HttpClient);
  private route = inject(ActivatedRoute);
  private readonly baseURL = '/api';

  articleId = 0;
  title = signal('');

  comments = signal<AdminComment[]>([]);
  hasMore = signal(false);
  loading = signal(false);
  counts = signal({ visible: 0, hidden: 0 });

  filter = signal<Filter>('all');
  ipFilter = signal<string | null>(null);

  selected = signal<Set<number>>(new Set());
  busy = signal(false);
  status = signal('');

  allSelected = computed(() => {
    const list = this.comments();
    const sel = this.selected();
    return list.length > 0 && list.every(c => sel.has(c.id));
  });

  /** Drops responses that belong to a previous filter/article. */
  private generation = 0;

  ngOnInit() {
    this.route.paramMap.subscribe(params => {
      this.articleId = Number(params.get('id'));
      this.title.set('');
      this.http.get<any>(`${this.baseURL}/articles/${this.articleId}`).subscribe({
        next: a => this.title.set(a?.title ?? ''),
        error: () => this.title.set('')
      });
      this.filter.set('all');
      this.ipFilter.set(null);
      this.reload();
    });
  }

  // ---- loading ----

  reload() {
    this.generation++;
    this.comments.set([]);
    this.selected.set(new Set());
    this.hasMore.set(false);
    this.loadPage();
  }

  loadMore() {
    const list = this.comments();
    if (list.length) this.loadPage(list[list.length - 1].id);
  }

  private loadPage(before?: number) {
    const gen = this.generation;
    let params = new HttpParams().set('state', this.filter());
    const ip = this.ipFilter();
    if (ip) params = params.set('ip', ip);
    if (before !== undefined) params = params.set('before', before);

    this.loading.set(true);
    this.http.get<AdminCommentPage>(`${this.baseURL}/articles/${this.articleId}/comments`, { params })
      .subscribe({
        next: page => {
          if (gen !== this.generation) return;
          this.comments.update(cur => before === undefined ? page.comments : [...cur, ...page.comments]);
          this.hasMore.set(page.hasMore);
          this.counts.set({ visible: page.visible, hidden: page.hidden });
          this.loading.set(false);
        },
        error: err => {
          if (gen !== this.generation) return;
          this.status.set('加载失败: ' + (err?.error?.error || err?.statusText || 'unknown error'));
          this.loading.set(false);
        }
      });
  }

  // ---- filters ----

  setFilter(f: Filter) {
    if (this.filter() === f) return;
    this.filter.set(f);
    this.reload();
  }

  /** Click an ip tag to see everything from that source on this article; click again to clear. */
  toggleIp(hash: string) {
    this.ipFilter.set(this.ipFilter() === hash ? null : hash);
    this.reload();
  }

  shortIp(hash: string): string {
    return hash.slice(0, 8);
  }

  // ---- selection ----

  isSelected(id: number): boolean {
    return this.selected().has(id);
  }

  toggle(id: number) {
    const next = new Set(this.selected());
    next.has(id) ? next.delete(id) : next.add(id);
    this.selected.set(next);
  }

  toggleAll() {
    this.selected.set(this.allSelected() ? new Set() : new Set(this.comments().map(c => c.id)));
  }

  // ---- actions ----

  hideSelected()   { this.setState([...this.selected()], 'hidden'); }
  showSelected()   { this.setState([...this.selected()], 'visible'); }
  deleteSelected() { this.remove([...this.selected()]); }

  setState(ids: number[], state: 'visible' | 'hidden') {
    if (!ids.length || this.busy()) return;
    this.busy.set(true);
    this.http.patch(`${this.baseURL}/comments`, { ids, state }).subscribe({
      next: () => {
        const idSet = new Set(ids);
        const flipped = this.comments().filter(c => idSet.has(c.id) && c.state !== state).length;
        this.counts.update(c => state === 'hidden'
          ? { visible: c.visible - flipped, hidden: c.hidden + flipped }
          : { visible: c.visible + flipped, hidden: c.hidden - flipped });

        // Under a state filter the flipped rows no longer belong in the list.
        this.comments.update(list => this.filter() === 'all'
          ? list.map(c => idSet.has(c.id) ? { ...c, state } : c)
          : list.filter(c => !idSet.has(c.id)));
        this.dropFromSelection(idSet);
        this.status.set('');
        this.busy.set(false);
      },
      error: err => {
        this.status.set('操作失败: ' + (err?.error?.error || err?.statusText || 'unknown error'));
        this.busy.set(false);
      }
    });
  }

  remove(ids: number[]) {
    if (!ids.length || this.busy()) return;
    if (!window.confirm(ids.length === 1 ? '永久删除这条评论？' : `永久删除 ${ids.length} 条评论？`)) return;

    this.busy.set(true);
    this.http.delete(`${this.baseURL}/comments`, { body: ids }).subscribe({
      next: () => {
        const idSet = new Set(ids);
        const gone = this.comments().filter(c => idSet.has(c.id));
        const goneVisible = gone.filter(c => c.state === 'visible').length;
        this.counts.update(c => ({ visible: c.visible - goneVisible, hidden: c.hidden - (gone.length - goneVisible) }));
        this.comments.update(list => list.filter(c => !idSet.has(c.id)));
        this.dropFromSelection(idSet);
        this.status.set('');
        this.busy.set(false);
      },
      error: err => {
        this.status.set('删除失败: ' + (err?.error?.error || err?.statusText || 'unknown error'));
        this.busy.set(false);
      }
    });
  }

  private dropFromSelection(ids: Set<number>) {
    const next = new Set(this.selected());
    ids.forEach(id => next.delete(id));
    this.selected.set(next);
  }
}
