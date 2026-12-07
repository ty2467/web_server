import { Component } from '@angular/core';

@Component({
  selector: 'app-survey',
  standalone: true,
  template: `
    <section class="survey-page">
      <iframe id="idy_frame"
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
      width: calc(100% - 40px);
      max-width: 1400px;
      margin: 0 auto;
    }
    .survey-page iframe {
      display: block;
      border: 0;
    }
  `],
})
export class SurveyComponent {}
