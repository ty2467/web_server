import { Component, signal } from '@angular/core';

@Component({
  selector: 'app-survey',
  standalone: true,
  template: `
    <section class="survey-page">
      @if (!loaded()) {
      <div class="survey-loading" aria-live="polite">
        載入中<span class="dot">.</span><span class="dot">.</span><span class="dot">.</span>
      </div>
      }
      <iframe id="idy_frame"
              [class.ready]="loaded()"
              (load)="loaded.set(true)"
              height="100%" width="100%"
              src="https://wj.qq.com/s2/28981923/4rew/"
              frameborder="0"
              style="min-height:650px"
              allowfullscreen
              sandbox="allow-same-origin allow-scripts allow-modals allow-downloads allow-forms allow-popups">
      </iframe>
    </section>
  `,
  styles: [`
    .survey-page {
      position: relative;
      width: calc(100% - 40px);
      max-width: 1400px;
      margin: 0 auto;
    }

    .survey-page iframe {
      display: block;
      border: 0;
      visibility: hidden;
    }

    .survey-page iframe.ready {
      visibility: visible;
    }

    .survey-loading {
      position: absolute;
      inset: 0;
      display: flex;
      align-items: center;
      justify-content: center;
      color: #ee812b;
      font-size: 1.2rem;
      font-weight: 700;
    }

    .survey-loading .dot {
      animation: blink 1.4s infinite both;
    }
    .survey-loading .dot:nth-child(2) { animation-delay: 0.2s; }
    .survey-loading .dot:nth-child(3) { animation-delay: 0.4s; }

    @keyframes blink {
      0%, 80%, 100% { opacity: 0; }
      40% { opacity: 1; }
    }
  `],
})
export class SurveyComponent {
  readonly loaded = signal(false);
}
