import { Component, inject, ChangeDetectionStrategy } from '@angular/core';
import { I18nService } from '../../core/i18n/i18n.service';

@Component({
  changeDetection: ChangeDetectionStrategy.Eager,
  selector: 'app-footer',
  templateUrl: './app-footer.component.html',
})
export class AppFooterComponent {
  protected readonly i18n = inject(I18nService);
}
