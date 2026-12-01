import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { ChatMessage, ChatResponse, PestPhotoAnalysis } from '../models/parcelle.models';

const API = 'http://localhost:8082/api';

@Injectable({ providedIn: 'root' })
export class AssistantService {
  private http = inject(HttpClient);

  /**
   * Chat général (aucune parcelle précise) : utilisé par le widget flottant. `idUser`, quand
   * connu (agriculteur connecté), permet à l'assistant de connaître ses parcelles/cultures.
   */
  chatGeneral(message: string, historique: ChatMessage[], idUser?: number | null): Observable<ChatResponse> {
    return this.http.post<ChatResponse>(`${API}/assistant/chat`, { message, historique, idUser });
  }

  /** Chat avec le contexte d'une parcelle précise. */
  chatParcelle(parcelleId: number, message: string, historique: ChatMessage[]): Observable<ChatResponse> {
    return this.http.post<ChatResponse>(`${API}/parcelles/${parcelleId}/assistant/chat`, { message, historique });
  }

  /** Analyse une photo de la culture (signes de maladie/ravageur). Ce n'est pas un diagnostic certain. */
  analyserPhoto(parcelleId: number, photo: File): Observable<PestPhotoAnalysis> {
    const form = new FormData();
    form.append('photo', photo);
    return this.http.post<PestPhotoAnalysis>(`${API}/parcelles/${parcelleId}/assistant/pest-photo`, form);
  }

  /** Analyse une photo sans parcelle précise : la plante n'est pas forcément cultivée sur une parcelle enregistrée. */
  analyserPhotoGeneral(photo: File): Observable<PestPhotoAnalysis> {
    const form = new FormData();
    form.append('photo', photo);
    return this.http.post<PestPhotoAnalysis>(`${API}/assistant/pest-photo`, form);
  }

  /** Synthèse vocale open source auto-hébergée (Piper, aucune clé API) : audio WAV du texte lu à voix haute. */
  texteEnVoix(texte: string): Observable<Blob> {
    return this.http.post(`${API}/assistant/tts`, { texte }, { responseType: 'blob' });
  }

  /**
   * Reconnaissance vocale open source auto-hébergée (faster-whisper, aucune clé API, aucun
   * service cloud) : transcrit un enregistrement audio en texte.
   */
  audioEnTexte(audio: Blob): Observable<{ texte: string }> {
    const form = new FormData();
    form.append('audio', audio, 'voix.webm');
    return this.http.post<{ texte: string }>(`${API}/assistant/stt`, form);
  }
}
