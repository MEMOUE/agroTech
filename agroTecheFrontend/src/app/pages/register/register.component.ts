import { Component, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { AuthService } from '../../core/services/auth.service';
import { RegisterRequest } from '../../core/models/auth.models';
import { LogoComponent } from '../../shared/logo/logo.component';
import { INDICATIFS_PAYS, type IndicatifPays } from '../../core/models/indicatifs-pays';

// Doit rester synchronisé avec RegisterRequest.password côté Agro-Auth (RegisterRequest.java)
const PASSWORD_PATTERN = /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)(?=.*[@$!%*?&_#-])[A-Za-z\d@$!%*?&_#-]{8,}$/;

@Component({
  selector: 'app-register',
  standalone: true,
  imports: [ReactiveFormsModule, RouterLink, LogoComponent],
  templateUrl: './register.component.html',
})
export class RegisterComponent {
  private fb = inject(FormBuilder);
  private auth = inject(AuthService);

  protected readonly indicatifs = INDICATIFS_PAYS;

  private readonly indicatifParDefaut =
    this.indicatifs.find(p => p.iso2 === 'CI')?.indicatif ?? this.indicatifs[0].indicatif;

  form = this.fb.nonNullable.group({
    username: ['', [Validators.required, Validators.minLength(3), Validators.maxLength(50)]],
    indicatif: [this.indicatifParDefaut, [Validators.required]],
    numero: ['', [Validators.required, Validators.pattern(/^[0-9]{6,12}$/)]],
    password: ['', [Validators.required, Validators.pattern(PASSWORD_PATTERN)]],
  });

  loading = signal(false);
  error = signal('');
  showPassword = signal(false);
  success = signal(false);

  protected menuIndicatifOuvert = signal(false);
  protected rechercheIndicatif = signal('');

  private sansAccents(texte: string): string {
    return texte.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase();
  }

  protected get indicatifsFiltres(): IndicatifPays[] {
    const q = this.sansAccents(this.rechercheIndicatif().trim());
    if (!q) return this.indicatifs;
    return this.indicatifs.filter(p =>
      this.sansAccents(p.nom).includes(q) || p.indicatif.includes(q) || p.iso2.toLowerCase().includes(q));
  }

  protected get paysSelectionne(): IndicatifPays {
    return this.indicatifs.find(p => p.indicatif === this.form.controls.indicatif.value)
      ?? this.indicatifs.find(p => p.iso2 === 'CI')!;
  }

  protected basculerMenuIndicatif(): void {
    this.menuIndicatifOuvert.update(v => !v);
  }

  protected urlDrapeau(iso2: string): string {
    return `https://flagcdn.com/24x18/${iso2.toLowerCase()}.png`;
  }

  protected choisirIndicatif(pays: IndicatifPays): void {
    this.form.controls.indicatif.setValue(pays.indicatif);
    this.menuIndicatifOuvert.set(false);
    this.rechercheIndicatif.set('');
  }

  private buildEmail(indicatif: string, numero: string): string {
    return `${indicatif}${numero.trim()}@agro.tel`;
  }

  submit(): void {
    if (this.form.invalid) { this.form.markAllAsTouched(); return; }
    const { username, indicatif, numero, password } = this.form.getRawValue();
    const payload: RegisterRequest = {
      username,
      name: username,
      email: this.buildEmail(indicatif, numero),
      password,
      role: 'AGRICULTEUR',
    };
    this.loading.set(true);
    this.error.set('');
    this.auth.register(payload).subscribe({
      next: () => this.success.set(true),
      error: err => {
        this.error.set(this.extractErrorMessage(err));
        this.loading.set(false);
      },
    });
  }

  /** Le backend renvoie soit { errors: { champ: message } } (validation), soit { error: message }. */
  private extractErrorMessage(err: any): string {
    const body = err?.error;
    if (body?.errors && typeof body.errors === 'object') {
      return Object.values(body.errors as Record<string, string>).join(' ');
    }
    if (typeof body?.error === 'string') return body.error;
    return 'Une erreur est survenue. Veuillez réessayer.';
  }
}
