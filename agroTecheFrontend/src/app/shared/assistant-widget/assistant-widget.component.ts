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
  protected demandeMicroEnCours = signal(false);
  protected pretAParler = signal(false);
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
    this.relacherMicro();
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
    // Tant que le navigateur affiche sa propre fenêtre d'autorisation du micro, notre signal
    // "enregistrement" reste à false (rien n'a encore démarré) : sans ce garde-fou, un clic
    // supplémentaire pendant cette attente relançait une 2e demande en parallèle, ce qui
    // donnait l'impression qu'il fallait cliquer deux fois pour que l'écoute démarre vraiment.
    if (this.demandeMicroEnCours()) return;
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      this.erreur.set("La dictée vocale n'est pas disponible sur ce navigateur.");
      return;
    }
    this.erreur.set(null);
    // Le micro reste ouvert entre deux dictées (voir arreterVocal) : on ne redemande
    // l'accès au système que la toute première fois, pour éviter le délai d'ouverture
    // du périphérique à chaque question.
    const dejaOuvert = this.flux?.getTracks().some(t => t.readyState === 'live');
    if (!dejaOuvert) {
      this.demandeMicroEnCours.set(true);
      try {
        // noiseSuppression peut couper une voix faible en la prenant pour du bruit ;
        // autoGainControl compense un micro peu sensible en amplifiant le niveau capté.
        this.flux = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: false, autoGainControl: true },
        });
      } catch (e) {
        this.erreur.set(this.messageErreurMicro((e as DOMException)?.name));
        return;
      } finally {
        this.demandeMicroEnCours.set(false);
      }
    }
    this.demarrerEnregistrement(this.flux!);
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
    this.pretAParler.set(false);
    this.surveillerSilence(flux);
  }

  /**
   * Arrête automatiquement l'enregistrement après un silence. Le seuil n'est pas fixe : un
   * micro peu sensible ou une pièce bruyante rendait l'ancien seuil fixe (12) soit jamais
   * atteint (on attendait indéfiniment, sans jamais s'arrêter), soit atteint par le bruit de
   * fond seul (on s'arrêtait avant que la personne ait parlé).
   *
   * On mesure donc le niveau ambiant pendant ~500 ms. Si la personne commence à parler dès le
   * clic (avant d'avoir vu/compris le signal "je vous écoute"), une moyenne serait faussée par
   * sa propre voix et rendrait le seuil trop haut pour jamais redétecter un silence ensuite —
   * on garde donc le niveau le PLUS BAS observé (un souffle, une pause entre deux mots), qui
   * reste une estimation fiable du bruit de fond même si la calibration chevauche la parole.
   */
  private surveillerSilence(flux: MediaStream): void {
    this.contexteAudio = new AudioContext();
    const source = this.contexteAudio.createMediaStreamSource(flux);
    const analyseur = this.contexteAudio.createAnalyser();
    analyseur.fftSize = 512;
    analyseur.smoothingTimeConstant = 0.2; // réaction rapide (défaut 0.8 = détection trop lente)
    source.connect(analyseur);
    const donnees = new Uint8Array(analyseur.frequencyBinCount);

    const MARGE_AU_DESSUS_DU_BRUIT = 8;
    const SEUIL_MAX = 40; // si le bruit ambiant capté est anormalement élevé, on plafonne
    const CALIBRATION_MS = 500;
    const SILENCE_MS = 900;
    const DUREE_MIN_MS = 500; // ne pas s'arrêter avant d'avoir vraiment pu parler
    const DUREE_MAX_MS = 20000; // filet de sécurité si le seuil n'est jamais atteint

    const debut = Date.now();
    let bruitMinObserve = Infinity;
    let seuil: number | null = null;
    let aParle = false;
    let dernierSonMs = Date.now();

    const niveauRms = (): number => {
      analyseur.getByteTimeDomainData(donnees);
      let sommeCarres = 0;
      for (const v of donnees) sommeCarres += (v - 128) * (v - 128);
      return Math.sqrt(sommeCarres / donnees.length);
    };

    const boucle = () => {
      if (!this.enregistrement()) return;
      const ecoule = Date.now() - debut;
      const niveau = niveauRms();

      if (seuil === null) {
        if (niveau < bruitMinObserve) bruitMinObserve = niveau;
        if (ecoule >= CALIBRATION_MS) {
          const base = bruitMinObserve === Infinity ? 0 : bruitMinObserve;
          seuil = Math.min(base + MARGE_AU_DESSUS_DU_BRUIT, SEUIL_MAX);
          dernierSonMs = Date.now();
          this.pretAParler.set(true);
        }
        requestAnimationFrame(boucle);
        return;
      }

      if (niveau > seuil) { aParle = true; dernierSonMs = Date.now(); }
      if (ecoule > DUREE_MAX_MS) { this.arreterVocal(); return; }
      if (aParle && ecoule > DUREE_MIN_MS && Date.now() - dernierSonMs > SILENCE_MS) {
        this.arreterVocal();
        return;
      }
      requestAnimationFrame(boucle);
    };
    requestAnimationFrame(boucle);
  }

  /**
   * N'arrête que l'enregistreur et l'analyse de silence : le flux micro (getUserMedia) reste
   * ouvert pour que la prochaine dictée démarre instantanément (voir basculerVocal). Il n'est
   * vraiment coupé qu'à la fermeture du widget (fermer -> relacherMicro).
   */
  private arreterVocal(): void {
    this.enregistrement.set(false);
    this.pretAParler.set(false);
    this.enregistreur?.stop();
    this.contexteAudio?.close();
    this.contexteAudio = undefined;
  }

  private relacherMicro(): void {
    this.flux?.getTracks().forEach(t => t.stop());
    this.flux = undefined;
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
