import { Component, computed, inject, signal, effect } from '@angular/core';
import { CommonModule, DatePipe } from '@angular/common';
import { ActivatedRoute, Router } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { Title, Meta } from '@angular/platform-browser';
import { Article, ARTICLE_SCHEMA_VERSION } from './article.model';
import { TrustedHtmlPipe } from './trusted-html.pipe';
import { ArticleCommentsComponent } from './article-comments.component';


@Component({
  selector: 'app-article-detail',
  standalone: true,
  imports: [CommonModule, DatePipe, TrustedHtmlPipe, ArticleCommentsComponent],
  templateUrl: './article-detail.component.html',
  styleUrl: './article-detail.component.scss',
})
export class ArticleDetailComponent {
  private title = inject(Title);
  private meta = inject(Meta);
  private router = inject(Router);
  private route = inject(ActivatedRoute);
  private http = inject(HttpClient);

  article = signal<Article | null>(null);
  suggestedArticles = signal<Array<Pick<Article, 'slug' | 'headline'>>>([]);

  /** True only when the article was genuinely revised after publication —
   *  a save-artifact gap under a minute doesn't count as an update. */
  showUpdated = computed(() => {
    const a = this.article();
    if (!a?.updatedAt) return false;
    return Date.parse(a.updatedAt) - Date.parse(a.publishedAt) > 60_000;
  });

  constructor() {
    // Populate from whatever the route resolver already fetched — no
    // duplicate request here, this just reads the resolved value.
    this.route.data.subscribe(data => {
      const resolved = data['article'] as Article | null;
      this.article.set(resolved);
      this.likeCount.set(resolved?.likeCount ?? 0);
      this.liked.set(resolved ? hasLiked(resolved.slug) : false);
      if (resolved) {
        this.fetchSuggested(resolved.slug);
      }
    });

    effect(() => {
      const a = this.article();
      if (!a) return;

      if (a.schema > ARTICLE_SCHEMA_VERSION) {
        console.warn('[article] payload schema newer than client', a.schema);
      }

      this.title.setTitle(a.headline);
      this.meta.updateTag({ name: 'description', content: a.dek ?? '' });
      this.meta.updateTag({ property: 'og:title', content: a.headline });
      this.meta.updateTag({ property: 'og:url', content: a.canonicalUrl });
      if (a.leadImage) {
        this.meta.updateTag({ property: 'og:image', content: a.leadImage.url });
      }
      this.setCanonical(a.canonicalUrl);
    });
  }

  viewCountLabel = computed(() => {
    const n = this.article()?.viewCount ?? 0;
    return n >= 10_000 ? (n / 10_000).toFixed(1).replace(/\.0$/, '') + '万'
      : n.toLocaleString();
  });

  likeCount = signal(0);
  liked = signal(false);

  likeCountLabel = computed(() => {
    const n = this.likeCount();
    return n >= 10_000 ? (n / 10_000).toFixed(1).replace(/\.0$/, '') + '万'
      : n.toLocaleString();
  });

  /** One like per browser. Optimistic +1; rolled back if the POST fails. */
  like(): void {
    const a = this.article();
    if (!a || this.liked()) return;

    this.liked.set(true);
    this.likeCount.update(n => n + 1);
    setLiked(a.slug, true);

    this.http.post(`/api/articles/${a.slug}/like`, null).subscribe({
      error: err => {
        console.error('like failed', err);
        setLiked(a.slug, false);
        if (this.article()?.slug === a.slug) {
          this.liked.set(false);
          this.likeCount.update(n => Math.max(0, n - 1));
        }
      },
    });
  }


  shareCopied = signal(false);

  /** Native share sheet where supported (Messages, WeChat, Mail, …);
   *  otherwise copy the canonical URL. */
  async share(): Promise<void> {
    const a = this.article();
    if (!a) return;

    const url = window.location.href;
    const data: ShareData = { title: a.headline, url };

    if (navigator.share && (!navigator.canShare || navigator.canShare(data))) {
      try {
        await navigator.share(data);
      } catch (err) {
        if ((err as DOMException).name !== 'AbortError') console.error('share failed', err);
      }
      return;
    }

    try {
      await navigator.clipboard.writeText(url);
      this.shareCopied.set(true);
      setTimeout(() => this.shareCopied.set(false), 2000);
    } catch (err) {
      console.error('copy link failed', err);
    }
  }


  /** Secondary, non-blocking — the article itself must still render if
   *  this fails, so it's fetched here rather than in the route resolver. */
  private fetchSuggested(slug: string): void {
    this.http
      .get<Array<Pick<Article, 'slug' | 'headline'>>>(`/api/articles/${slug}/suggested`)
      .subscribe({
        next: list => this.suggestedArticles.set(list),
        error: err => console.error('suggested articles fetch failed', err),
      });
  }

  goToArticle(slug: string): void {
    this.router.navigate(['/article', slug]);
  }

  private setCanonical(url: string): void {
    let link = document.querySelector<HTMLLinkElement>('link[rel="canonical"]');
    if (!link) {
      link = document.createElement('link');
      link.rel = 'canonical';
      document.head.appendChild(link);
    }
    link.href = url;
  }
}
const LIKED_KEY = 'phx.likedArticles';

function readLiked(): string[] {
  try {
    const v = JSON.parse(localStorage.getItem(LIKED_KEY) ?? '[]');
    return Array.isArray(v) ? v : [];
  } catch {
    return [];
  }
}

function hasLiked(slug: string): boolean {
  return readLiked().includes(slug);
}

function setLiked(slug: string, on: boolean): void {
  try {
    const list = readLiked().filter(s => s !== slug);
    if (on) list.push(slug);
    localStorage.setItem(LIKED_KEY, JSON.stringify(list));
  } catch {
    /* storage unavailable — like still counts server-side, just not remembered */
  }
}

