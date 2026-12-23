import { requireNativeModule, type NativeModule } from "expo";

export type Device = { id: string; name: string; kind: "mac" | "android"; enabled: boolean; online: boolean };

type Kind = "Image" | "Text" | "Code" | "Screenshot";

/** A saved clip. `from` is missing when it was copied on this phone, and `preview` is empty for images. */
export type Entry = { id: string; kind: Kind; from?: string; time: number; preview: string };

export type State = {
  status: "unpaired" | "tailscale" | "connecting" | "connected";
  /** This phone's device ID. */
  id: string;
  devices: Device[];
  /** The last clip sent or received. `from` is missing when it was copied on this phone. */
  last?: { kind: Kind; from?: string; time: number };
  /** Whether the accessibility service is on. */
  service: boolean;
  /** Whether a Mac can offer to pair. False while Tailscale is off. */
  listening: boolean;
  /** A Mac that is asking to pair. It shows the same number. */
  offer?: { name: string; number: string };
  /** One-time codes: whether to copy them, and what Android allows. */
  codes: { on: boolean; texts: boolean; notifications: boolean; battery: boolean };
  /** Screenshots: whether to send them, and whether Android allows reading photos. */
  screenshots: { on: boolean; photos: boolean };
  /** `version` changes whenever the saved clips do. */
  history: { on: boolean; count: number; version: number };
};

declare class ClipModule extends NativeModule<{ change(event: { state: string }): void }> {
  state(): Promise<string>;
  read(): Promise<void>;
  retry(): Promise<void>;
  scan(): Promise<string | null>;
  hostOf(link: string): Promise<string | null>;
  pair(link: string): Promise<void>;
  accept(number: string): Promise<void>;
  unpair(): Promise<void>;
  toggle(id: string, enabled: boolean): Promise<void>;
  setCodes(on: boolean): Promise<void>;
  setScreenshots(on: boolean): Promise<void>;
  /** The saved clips as JSON, newest first. */
  history(): Promise<string>;
  /** A small version of a saved image, as a data address. */
  small(id: string): Promise<string | null>;
  /** Copies a saved clip and sends it. False if it is gone. */
  again(id: string): Promise<boolean>;
  forget(id: string): Promise<void>;
  clearHistory(): Promise<void>;
  /** Turning it off deletes the saved clips. */
  setHistory(on: boolean): Promise<void>;
  openNotificationAccess(): Promise<void>;
  allowBackground(): Promise<void>;
  openAccessibility(): Promise<void>;
}

export default requireNativeModule<ClipModule>("Clip");
