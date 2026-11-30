import { Component, Input, OnChanges, SimpleChanges, computed, inject, signal } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import {
  ArticleComment, CommentPage, COMMENT_MAX_CHARS,
  checkComment, commentLength, normalizeComment,
  getDeleteToken, saveDeleteToken, dropDeleteToken,
} from './comment.model';

const MESSAGES: Record<string, string> = {
  length: `评论不能超过 ${COMMENT_MAX_CHARS} 字`,
  chars: '评论仅支持中文和英文（含数字和标点）',
  empty: '评论不能为空',
  rate: '发言太频繁，请稍后再试',
  notfound: '该文章不存在或已下线',
  network: '发送失败，请稍后再试',
};

@Component({
  selector: 'app-article-comments',
  standalone: true,
  imports: [CommonModule, DatePipe],
  templateUrl: './article-comments.component.html',
  styleUrl: './article-comments.component.scss',
})
export class ArticleCommentsComponent implements OnChanges {
  @Input({ required: true }) slug!: string;

  private http = inject(HttpClient);

  readonly max = COMMENT_MAX_CHARS;

  comments = signal<ArticleComment[]>([]);
  total = signal(0);
  hasMore = signal(false);
  loading = signal(false);

  draft = signal('');
  submitting = signal(false);
  serverError = signal<string | null>(null);

  private normalized = computed(() => normalizeComment(this.draft()));
  draftLength = computed(() => commentLength(this.normalized()));

  /** Live problem with the draft; 'empty' is silent (button just stays disabled). */
  draftProblem = computed(() => {
    const p = checkComment(this.normalized());
    return p && p !== 'empty' ? MESSAGES[p] : null;
  });

  canSubmit = computed(() => !this.submitting() && checkComment(this.normalized()) === null);

  /** Bumped per slug so responses for a previous article are dropped. */
  private generation = 0;

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['slug']) {
      this.generation++;
      this.comments.set([]);
      this.total.set(0);
      this.hasMore.set(false);
      this.loading.set(false);
      this.draft.set('');
      this.serverError.set(null);
      this.loadPage();
    }
  }

  onInput(event: Event): void {
    this.draft.set((event.target as HTMLTextAreaElement).value);
    this.serverError.set(null);
  }

  loadMore(): void {
    const list = this.comments();
    if (list.length) this.loadPage(list[list.length - 1].id);
  }

  private loadPage(before?: number): void {
    const gen = this.generation;
    let params = new HttpParams();
    if (before !== undefined) params = params.set('before', before);

    this.loading.set(true);
    this.http
      .get<CommentPage>(`/api/articles/${encodeURIComponent(this.slug)}/comments`, { params })
      .subscribe({
        next: page => {
          if (gen !== this.generation) return;
          this.comments.update(cur => before === undefined ? page.comments : [...cur, ...page.comments]);
          this.hasMore.set(page.hasMore);
          this.total.set(page.total);
          this.loading.set(false);
        },
        error: err => {
          if (gen !== this.generation) return;
          console.error('comments fetch failed', err);
          this.loading.set(false);
        },
      });
  }

  submit(): void {
    if (!this.canSubmit()) return;
    const gen = this.generation;
    const body = this.normalized();

    this.submitting.set(true);
    this.serverError.set(null);
    this.http
      .post<ArticleComment>(`/api/articles/${encodeURIComponent(this.slug)}/comments`, { body })
      .subscribe({
        next: created => {
          this.submitting.set(false);
          if (created.deleteToken) saveDeleteToken(created.id, created.deleteToken);
          if (gen !== this.generation) return;
          this.comments.update(cur => [created, ...cur]);
          this.total.update(n => n + 1);
          this.draft.set('');
        },
        error: (err: HttpErrorResponse) => {
          this.submitting.set(false);
          if (gen !== this.generation) return;
          const code =
            err.status === 429 ? 'rate'
            : err.status === 404 ? 'notfound'
            : err.status === 400 && typeof err.error?.error === 'string' ? err.error.error
            : 'network';
          this.serverError.set(MESSAGES[code] ?? MESSAGES['network']);
        },
      });
  }

  deletingId = signal<number | null>(null);

  canDelete(c: ArticleComment): boolean {
    return getDeleteToken(c.id) !== null;
  }

  remove(c: ArticleComment): void {
    const token = getDeleteToken(c.id);
    if (!token || this.deletingId() !== null) return;
    if (!window.confirm('确定删除这条评论？')) return;

    this.deletingId.set(c.id);
    this.http
      .delete(`/api/articles/${encodeURIComponent(this.slug)}/comments/${c.id}`, {
        headers: { 'X-Delete-Token': token },
      })
      .subscribe({
        next: () => {
          dropDeleteToken(c.id);
          this.deletingId.set(null);
          this.comments.update(cur => cur.filter(x => x.id !== c.id));
          this.total.update(n => Math.max(0, n - 1));
        },
        error: (err: HttpErrorResponse) => {
          this.deletingId.set(null);
          if (err.status === 404) {
            // already gone, or token no longer valid — either way stop offering delete
            dropDeleteToken(c.id);
            this.comments.update(cur => cur.filter(x => x.id !== c.id));
            this.total.update(n => Math.max(0, n - 1));
          } else {
            console.error('comment delete failed', err);
          }
        },
      });
  }

  trackById(_: number, c: ArticleComment): number {
    return c.id;
  }
}
