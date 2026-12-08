import { ChangeDetectionStrategy, Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { AuthService } from '../../services/auth.service';
import { UserService } from '../../services/user.service';
import { ToastService } from '../../services/toast.service';
import { AddressBookComponent } from '../shared/address-book/address-book.component';
import { WalletPanelComponent } from '../shared/wallet-panel/wallet-panel.component';
import { PhotoUploaderComponent } from '../shared/photo-uploader/photo-uploader.component';
import { StoredImage } from '../../models/media.model';

import { NotificationPreferencesComponent } from './notification-preferences/notification-preferences.component';
import { EmailChangeComponent } from './email-change/email-change.component';
@Component({
  selector: 'app-settings',
  imports: [ReactiveFormsModule, AddressBookComponent, WalletPanelComponent, PhotoUploaderComponent, NotificationPreferencesComponent, EmailChangeComponent],
  templateUrl: './settings.component.html',
  styleUrl: './settings.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SettingsComponent implements OnInit {
  private auth = inject(AuthService);
  private userService = inject(UserService);
  private toast = inject(ToastService);
  private fb = inject(FormBuilder);

  public user = this.auth.user;
  public username = computed(() => this.user()?.username ?? '');
  public isSeller = this.auth.isSeller;

  public form = this.fb.nonNullable.group({
    fullName: ['', Validators.maxLength(100)],
    makerStory: ['', Validators.maxLength(2000)],
    city: ['', Validators.maxLength(100)],
  });

  /** The workshop photo as an uploaded image (PLAN.md 7.2): zero or one. */
  readonly workshopPhoto = signal<StoredImage[]>([]);
  private savedPhoto = signal<StoredImage | null>(null);
  readonly photoBusy = signal(false);
  readonly triedSaving = signal(false);
  readonly photoChanged = computed(() => {
    const now = this.workshopPhoto()[0] ?? null;
    const saved = this.savedPhoto();
    return now?.mediaId !== saved?.mediaId || (now?.alt ?? '') !== (saved?.alt ?? '');
  });

  ngOnInit(): void {
    const id = this.user()?.id;
    if (!id) return;
    this.userService.getUserProfile(id).subscribe({
      next: (data) => {
        this.form.reset({
          fullName: data.fullName || data.username || '',
          makerStory: data.makerStory ?? '',
          city: data.city ?? '',
        });
        this.setSavedPhoto(data.workshopImage ?? null);
      },
      error: (err: unknown) => this.toast.apiError(err, 'Your profile couldn’t be loaded.'),
    });
  }

  private setSavedPhoto(photo: StoredImage | null): void {
    this.savedPhoto.set(photo);
    this.workshopPhoto.set(photo ? [photo] : []);
  }

  saveProfile(): void {
    const id = this.user()?.id;
    this.triedSaving.set(true);
    if (!id || this.form.invalid || this.photoBusy()) return;
    const photo = this.workshopPhoto()[0] ?? null;
    if (photo && !photo.alt.trim()) return;
    const update = {
      ...this.form.getRawValue(),
      ...(this.photoChanged() ? { workshopImage: photo ? { mediaId: photo.mediaId, alt: photo.alt.trim() } : null } : {}),
    };
    this.userService.updateProfile(id, update).subscribe({
      next: () => {
        this.form.markAsPristine();
        this.savedPhoto.set(photo);
        this.toast.success('Profile saved.');
      },
      error: (err: unknown) => this.toast.apiError(err, 'Your profile wasn’t saved. Try again.'),
    });
  }
}
