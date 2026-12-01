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
  protected transcriptionEnCours = signal(false);
  protected erreur = signal<string | null>(null);

  @ViewChild('fichierPhoto') private fichierPhotoRef?: ElementRef<HTMLInputElement>;
  private audioEnCours?: HTMLAudioElement;
  private flux?: MediaStream;
  private enregistreur?: MediaRecorder;
  private morceauxAudio: Blob[] = [];
  private contexteAudio?: AudioContext;
  private annulerProchainEnvoi = false;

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
    this.annulerProchainEnvoi = true;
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
   * Dictée vocale : enregistre le micro (MediaRecorder) et l'envoie à la reconnaissance vocale
   * auto-hébergée (faster-whisper, aucune clé API, aucun service cloud — contrairement à l'API
   * de dictée du navigateur, qui dépend des serveurs de Google et nécessite internet).
   * Dès que l'agriculteur arrête de parler (silence détecté), la question part automatiquement
   * et la réponse est lue à voix haute : un utilisateur qui ne sait pas lire ou écrire peut ainsi
   * échanger avec l'assistant uniquement à la voix.
   */
  protected async basculerVocal(): Promise<void> {
    if (this.enregistrement()) {
      this.arreterVocal();
      return;
    }
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      this.erreur.set("La dictée vocale n'est pas disponible sur ce navigateur.");
      return;
    }
    this.erreur.set(null);
    try {
      this.flux = await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch (e) {
      this.erreur.set(this.messageErreurMicro((e as DOMException)?.name));
      return;
    }
    this.demarrerEnregistrement(this.flux);
  }

  private demarrerEnregistrement(flux: MediaStream): void {
    this.morceauxAudio = [];
    this.annulerProchainEnvoi = false;
    const type = ['audio/webm;codecs=opus', 'audio/webm', 'audio/ogg;codecs=opus']
      .find(t => MediaRecorder.isTypeSupported(t));
    this.enregistreur = type ? new MediaRecorder(flux, { mimeType: type }) : new MediaRecorder(flux);
    this.enregistreur.ondataavailable = (e) => { if (e.data.size > 0) this.morceauxAudio.push(e.data); };
    this.enregistreur.onstop = () => this.surEnregistrementTermine();
    this.enregistreur.start();
    this.enregistrement.set(true);
    this.surveillerSilence(flux);
  }

  /** Arrête automatiquement l'enregistrement ~1,2 s après la fin de la parole détectée. */
  private surveillerSilence(flux: MediaStream): void {
    this.contexteAudio = new AudioContext();
    const source = this.contexteAudio.createMediaStreamSource(flux);
    const analyseur = this.contexteAudio.createAnalyser();
    analyseur.fftSize = 512;
    source.connect(analyseur);
    const donnees = new Uint8Array(analyseur.frequencyBinCount);

    const SEUIL = 12;
    const SILENCE_MS = 1200;
    let aParle = false;
    let dernierSonMs = Date.now();

    const boucle = () => {
      if (!this.enregistrement()) return;
      analyseur.getByteTimeDomainData(donnees);
      let somme = 0;
      for (const v of donnees) somme += Math.abs(v - 128);
      const niveau = somme / donnees.length;
      if (niveau > SEUIL) { aParle = true; dernierSonMs = Date.now(); }
      if (aParle && Date.now() - dernierSonMs > SILENCE_MS) {
        this.arreterVocal();
        return;
      }
      requestAnimationFrame(boucle);
    };
    requestAnimationFrame(boucle);
  }

  private arreterVocal(): void {
    this.enregistrement.set(false);
    this.enregistreur?.stop();
    this.flux?.getTracks().forEach(t => t.stop());
    this.contexteAudio?.close();
    this.contexteAudio = undefined;
  }

  private surEnregistrementTermine(): void {
    const annule = this.annulerProchainEnvoi;
    this.annulerProchainEnvoi = false;
    if (annule || this.morceauxAudio.length === 0) return;

    const audio = new Blob(this.morceauxAudio, { type: this.enregistreur?.mimeType || 'audio/webm' });
    this.transcriptionEnCours.set(true);
    this.assistantService.audioEnTexte(audio).subscribe({
      next: ({ texte }) => {
        this.transcriptionEnCours.set(false);
        if (!texte?.trim()) {
          this.erreur.set("Je n'ai pas compris, réessayez en parlant plus près du micro.");
          return;
        }
        this.saisie.set(texte.trim());
        this.envoyer(true);
      },
      error: () => {
        this.transcriptionEnCours.set(false);
        this.erreur.set("Reconnaissance vocale indisponible pour le moment. Réessayez, ou écrivez votre question.");
      },
    });
  }

  /** Message clair pour chaque cause d'échec d'accès au micro (sinon rien ne s'affichait). */
  private messageErreurMicro(nom?: string): string {
    switch (nom) {
      case 'NotAllowedError':
      case 'PermissionDeniedError':
        return "Micro refusé. Autorisez l'accès au micro pour ce site dans votre navigateur, puis réessayez.";
      case 'NotFoundError':
      case 'DevicesNotFoundError':
        return "Aucun micro détecté sur cet appareil.";
      default:
        return "Impossible d'accéder au micro. Réessayez.";
    }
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
