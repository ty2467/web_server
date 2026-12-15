import { Component, computed, inject, signal } from '@angular/core';
import { Router, RouterLink } from '@angular/router';

const NOT_FOUND_UI = {
  en: {
    title: 'Page not found',
    head: 'The page you requested does not exist or has been removed.',
    sub: 'Check the URL, or head back to the homepage for the latest news.',
    home: 'Back to home',
    toggle: '中',
    lang: 'en',
  },
  zh: {
    title: '找不到此頁面',
    head: '您訪問的頁面不存在或已被移除。',
    sub: '請檢查網址，或返回首頁瀏覽最新新聞。',
    home: '返回首頁',
    toggle: 'EN',
    lang: 'zh-Hant',
  },
} as const;

type NotFoundLang = keyof typeof NOT_FOUND_UI;

@Component({
  selector: 'app-not-found',
  standalone: true,
  imports: [RouterLink],
  templateUrl: './not-found.component.html',
  styleUrls: ['./not-found.component.css'],
})
export class NotFoundComponent {
  readonly path = safeDecode(inject(Router).url);

  readonly lang = signal<NotFoundLang>('en');
  readonly t = computed(() => NOT_FOUND_UI[this.lang()]);

  toggleLang(): void {
    this.lang.update(l => (l === 'en' ? 'zh' : 'en'));
  }
}

/** a malformed %-sequence in the URL would make decodeURIComponent throw */
function safeDecode(s: string): string {
  try {
    return decodeURIComponent(s);
  } catch {
    return s;
  }
}
