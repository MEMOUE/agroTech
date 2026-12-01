import { Component, ElementRef, ViewChild, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../../core/services/auth.service';
import { AssistantService } from '../../core/services/assistant.service';
import { ChatMessage } from '../../core/models/parcelle.models';

@Component({
  selector: 'app-assistant-widget',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './assistant-widget.component.html',
  styleUrl: './assistant-widget.component.css',
})
export class AssistantWidgetComponent {
  private router = inject(Router);
  private assistantService = inject(AssistantService);
  protected auth = inject(AuthService);

  /** 'ferme' = robot fermé ; 'menu' = 3 icônes (vocal/photo/chat) ; 'chat' = fenêtre de discussion. */
  protected vue = signal<'ferme' | 'menu' | 'chat'>('ferme');
  protected messages = signal<ChatMessage[]>([]);
  protected saisie = signal('');
  protected envoiEnCours = signal(false);
  protected photoEnCours = signal(false);
  protected enregistrement = signal(false);
  protected erreur = signal<string | null>(null);

  @ViewChild('fichierPhoto') private fichierPhotoRef?: ElementRef<HTMLInputElement>;
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  private recognition: any = null;
  private audioEnCours?: HTMLAudioElement;

  constructor() {
    // Profil (et son id) nécessaire pour que le chat général connaisse les parcelles de
    // l'agriculteur ; peut ne pas être encore chargé si on arrive directement sur cette page.
    if (this.auth.isLoggedIn() && !this.auth.currentUser()) {
      this.auth.getProfile().subscribe({ error: () => {} });
    }
  }

  protected basculerMenu(): void {
    this.vue.update(v => (v === 'ferme' ? 'menu' : 'ferme'));
  }

  protected ouvrirChat(): void {
    this.vue.set('chat');
  }

  protected ouvrirPhoto(): void {
    if (!this.auth.isLoggedIn()) return; // analyse de photo réservée aux comptes connectés
    this.vue.set('chat');
    setTimeout(() => this.fichierPhotoRef?.nativeElement.click());
  }

  protected ouvrirVocal(): void {
    this.vue.set('chat');
    setTimeout(() => this.basculerVocal());
  }

  protected fermer(): void {
    this.vue.set('ferme');
    this.arreterVocal();
    this.arreterLecture();
  }

  /**
   * @param parlerReponse Lire la réponse à voix haute à l'arrivée (échange 100% vocal, pour un
   * agriculteur qui ne sait pas lire/écrire) : déclenché automatiquement après une dictée.
   */
  protected envoyer(parlerReponse = false): void {
    const texte = this.saisie().trim();
    if (!texte || this.envoiEnCours()) return;

    const historique = this.messages();
    this.messages.update(m => [...m, { role: 'user', content: texte }]);
    this.saisie.set('');
    this.erreur.set(null);
    this.envoiEnCours.set(true);

    const parcelleId = this.idParcelleCourante();
    const appel$ = parcelleId
      ? this.assistantService.chatParcelle(parcelleId, texte, historique)
      : this.assistantService.chatGeneral(texte, historique, this.auth.currentUser()?.id);

    appel$.subscribe({
      next: (res) => {
        this.messages.update(m => [...m, { role: 'assistant', content: res.reponse }]);
        this.envoiEnCours.set(false);
        if (parlerReponse) this.lireAVoixHaute(res.reponse);
      },
      error: () => {
        this.erreur.set("L'assistant est momentanément indisponible. Réessayez plus tard.");
        this.envoiEnCours.set(false);
      },
    });
  }

  /**
   * Dictée vocale (reconnaissance du navigateur). Dès que l'agriculteur arrête de parler, la
   * question part automatiquement et la réponse est lue à voix haute : un utilisateur qui ne
   * sait pas lire ou écrire peut ainsi échanger avec l'assistant uniquement à la voix.
   */
  protected basculerVocal(): void {
    if (this.enregistrement()) {
      this.arreterVocal();
      return;
    }
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const SR: any = (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition;
    if (!SR) {
      this.erreur.set("La dictée vocale n'est pas disponible sur ce navigateur.");
      return;
    }
    this.erreur.set(null);
    this.recognition = new SR();
    this.recognition.lang = 'fr-FR';
    this.recognition.interimResults = false;
    this.recognition.maxAlternatives = 1;
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    this.recognition.onresult = (e: any) => {
      const texte = e.results[0][0].transcript as string;
      this.saisie.set(this.saisie() ? `${this.saisie()} ${texte}` : texte);
    };
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    this.recognition.onerror = (e: any) => {
      this.enregistrement.set(false);
      this.erreur.set(this.messageErreurVocale(e?.error));
    };
    this.recognition.onend = () => {
      this.enregistrement.set(false);
      if (this.saisie().trim()) this.envoyer(true);
    };
    try {
      this.recognition.start();
      this.enregistrement.set(true);
    } catch {
      this.erreur.set("Impossible de démarrer le micro. Réessayez.");
    }
  }

  /** Message clair pour chaque cause d'échec de la dictée (sinon rien ne s'affichait). */
  private messageErreurVocale(code?: string): string {
    switch (code) {
      case 'not-allowed':
      case 'permission-denied':
        return "Micro refusé. Autorisez l'accès au micro pour ce site dans votre navigateur, puis réessayez.";
      case 'no-speech':
        return "Aucune parole détectée. Réessayez en parlant juste après avoir appuyé sur le micro.";
      case 'audio-capture':
        return "Aucun micro détecté sur cet appareil.";
      case 'network':
        return "Dictée vocale indisponible : connexion internet requise pour reconnaître la voix.";
      default:
        return "La dictée vocale a échoué. Réessayez, ou écrivez votre question.";
    }
  }

  private arreterVocal(): void {
    this.recognition?.stop();
    this.enregistrement.set(false);
  }

  /**
   * Synthèse vocale open source auto-hébergée (Piper, via sentinel-service — aucune clé API,
   * aucun service tiers) : récupère l'audio de la réponse et le joue. Pas bloquant si le
   * service de synthèse est indisponible : la réponse reste affichée en texte.
   */
  private lireAVoixHaute(texte: string): void {
    if (!texte) return;
    this.arreterLecture();
    this.assistantService.texteEnVoix(texte).subscribe({
      next: (audio) => {
        const url = URL.createObjectURL(audio);
        this.audioEnCours = new Audio(url);
        this.audioEnCours.onended = () => URL.revokeObjectURL(url);
        this.audioEnCours.play();
      },
      error: () => {}, // la réponse reste lisible à l'écran même sans lecture vocale
    });
  }

  private arreterLecture(): void {
    this.audioEnCours?.pause();
    this.audioEnCours = undefined;
  }

  /**
   * Photo de plante : si on est sur une fiche parcelle, l'analyse utilise son contexte (cultures
   * en cours, etc.) ; sinon la photo n'est pas forcément d'une plante cultivée sur une parcelle
   * enregistrée (ex. widget flottant depuis le tableau de bord) : on l'analyse sans ce contexte.
   */
  protected surPhotoSelectionnee(event: Event): void {
    const input = event.target as HTMLInputElement;
    const fichier = input.files?.[0];
    if (!fichier) return;

    this.messages.update(m => [...m, { role: 'user', content: `📷 ${fichier.name}` }]);
    this.photoEnCours.set(true);
    this.erreur.set(null);

    const parcelleId = this.idParcelleCourante();
    const appel$ = parcelleId
      ? this.assistantService.analyserPhoto(parcelleId, fichier)
      : this.assistantService.analyserPhotoGeneral(fichier);

    appel$.subscribe({
      next: (a) => {
        const hypotheses = a.hypotheses.map(h => `• ${h.cause} (confiance ${h.confiance})`).join('\n');
        const texte = [a.observations, hypotheses, a.recommandation && `👉 ${a.recommandation}`, `⚠️ ${a.avertissement}`]
          .filter(Boolean).join('\n');
        this.messages.update(m => [...m, { role: 'assistant', content: texte }]);
        this.photoEnCours.set(false);
      },
      error: () => {
        this.erreur.set("Analyse de la photo indisponible pour le moment.");
        this.photoEnCours.set(false);
      },
    });
    input.value = '';
  }

  private idParcelleCourante(): number | null {
    const m = this.router.url.match(/^\/parcelles\/(\d+)(?:\/|$)/);
    return m ? Number(m[1]) : null;
  }
}
