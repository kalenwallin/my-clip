import React, { useEffect, useRef, useState } from "react";
import {
  Alert,
  AppState,
  Image,
  Linking,
  type Permission,
  PermissionsAndroid,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  View,
} from "react-native";
import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";
import { StatusBar } from "expo-status-bar";
import { Manrope_500Medium, Manrope_700Bold, useFonts } from "@expo-google-fonts/manrope";
import { ArrowDownToLine, ArrowUpFromLine, Camera, KeyRound, Laptop, MousePointerClick, QrCode, Smartphone, WifiOff, type LucideIcon } from "lucide-react-native";
import Clip, { type Device, type State } from "./modules/clip";

const amber = "#ffb83d",
  ink = "#14120d",
  dim = "#b3ab9a",
  white = "#fbf7ee";

const s = StyleSheet.create({
  screen: { flex: 1, backgroundColor: ink },
  body: { padding: 20, gap: 14 },
  header: { flexDirection: "row", alignItems: "center", gap: 12, paddingVertical: 8 },
  mark: { width: 44, height: 44 },
  brand: { color: white, fontFamily: "Manrope_700Bold", fontSize: 26 },
  text: { color: white, fontFamily: "Manrope_500Medium", fontSize: 16 },
  title: { color: white, fontFamily: "Manrope_700Bold", fontSize: 17 },
  dim: { color: dim, fontFamily: "Manrope_500Medium", fontSize: 14, lineHeight: 20 },
  card: { backgroundColor: "#201d16", borderColor: "#37322a", borderWidth: 1, borderRadius: 24, overflow: "hidden" },
  pad: { padding: 18, gap: 12 },
  row: { flexDirection: "row", alignItems: "center", gap: 14, paddingHorizontal: 18, paddingVertical: 14, minHeight: 72 },
  line: { borderTopWidth: 1, borderColor: "#37322a" },
  grow: { flex: 1 },
  button: { alignItems: "center", justifyContent: "center", flexDirection: "row", gap: 9, minHeight: 50, borderRadius: 16, backgroundColor: amber, paddingHorizontal: 18 },
  buttonText: { color: ink, fontFamily: "Manrope_700Bold", fontSize: 16 },
  quiet: { backgroundColor: "#332e23" },
  number: { color: amber, fontFamily: "Manrope_700Bold", fontSize: 40, letterSpacing: 6, textAlign: "center" },
  link: { alignSelf: "center", padding: 12 },
  field: { backgroundColor: "#14120d", color: white, borderRadius: 14, padding: 14, fontFamily: "Manrope_500Medium", fontSize: 15 },
});

function Button({ label, icon, quiet, onPress }: { label: string; icon?: React.ReactNode; quiet?: boolean; onPress: () => void }) {
  return (
    <Pressable accessibilityRole="button" onPress={onPress} style={({ pressed }) => [s.button, quiet && s.quiet, pressed && { opacity: 0.75 }]}>
      {icon}
      <Text style={[s.buttonText, quiet && { color: white }]}>{label}</Text>
    </Pressable>
  );
}

function Notice({ icon, title, children }: { icon: React.ReactNode; title: string; children: React.ReactNode }) {
  return (
    <View style={[s.card, s.pad]}>
      <View style={{ flexDirection: "row", alignItems: "center", gap: 12 }}>
        {icon}
        <Text style={[s.title, s.grow]}>{title}</Text>
      </View>
      {children}
    </View>
  );
}

function DeviceRow({ device, state, first }: { device: Device; state: State; first: boolean }) {
  const self = device.id === state.id;
  const connected = state.status === "connected";
  const Icon = device.kind === "mac" ? Laptop : Smartphone;
  const online = self || (connected && device.online);
  const detail = !device.enabled ? "Not syncing" : self ? "This phone" : online ? "Connected" : "Offline";
  // The Mac keeps the list, so other devices can only be switched while it is reachable.
  const locked = !self && !connected;
  return (
    <View style={[s.row, !first && s.line]}>
      <Icon color={device.enabled ? amber : dim} size={24} />
      <View style={s.grow}>
        <Text style={s.title} numberOfLines={1}>{device.name}</Text>
        <Text style={s.dim}>{detail}</Text>
      </View>
      <Switch
        accessibilityLabel={`Sync ${device.name}`}
        value={device.enabled}
        disabled={locked}
        onValueChange={(on) => Clip.toggle(device.id, on)}
        trackColor={{ true: amber, false: "#4a4436" }}
        thumbColor={white}
        style={locked && { opacity: 0.45 }}
      />
    </View>
  );
}

const allow = async (...permissions: string[]) => {
  const results = await PermissionsAndroid.requestMultiple(permissions as Permission[]);
  // Android stops asking after a permission is refused twice.
  if (Object.values(results).includes("never_ask_again")) Linking.openSettings();
  Clip.read();
};

type Step = { label: string; onPress: () => void };

/** Something MyClip sends by itself, and the buttons for what Android still has to allow. */
function Automatic(props: {
  icon: LucideIcon; title: string; detail: string; label: string; on: boolean; onChange: (on: boolean) => void;
  why: string; missing: (Step | false)[];
}) {
  const { icon: Icon, on } = props;
  const missing = props.missing.filter((step) => !!step);
  return (
    <View style={s.card}>
      <View style={s.row}>
        <Icon color={on ? amber : dim} size={24} />
        <View style={s.grow}>
          <Text style={s.title}>{props.title}</Text>
          <Text style={s.dim}>{props.detail}</Text>
        </View>
        <Switch
          accessibilityLabel={props.label}
          value={on}
          onValueChange={props.onChange}
          trackColor={{ true: amber, false: "#4a4436" }}
          thumbColor={white}
        />
      </View>
      {on && missing.length > 0 && (
        <View style={[s.pad, s.line]}>
          <Text style={s.dim}>{props.why}</Text>
          {missing.map((step) => <Button key={step.label} quiet {...step} />)}
        </View>
      )}
    </View>
  );
}

const Codes = ({ codes }: { codes: State["codes"] }) => (
  <Automatic
    icon={KeyRound}
    title="One-time codes"
    detail={codes.on ? "Copied from texts, emails and chats" : "Not copied"}
    label="Copy one-time codes"
    on={codes.on}
    onChange={(on) => Clip.setCodes(on)}
    why="MyClip looks for codes on your phone. Only the code is copied and sent, never the message."
    missing={[
      !codes.texts && { label: "Allow texts", onPress: () => allow("android.permission.RECEIVE_SMS") },
      !codes.notifications && { label: "Allow notifications", onPress: () => Clip.openNotificationAccess() },
      !codes.battery && { label: "Allow while locked", onPress: () => Clip.allowBackground() },
    ]}
  />
);

// Android 14 only offers to share some photos if the app names both permissions.
const photos =
  Number(Platform.Version) < 33 ? ["android.permission.READ_EXTERNAL_STORAGE"]
  : Number(Platform.Version) < 34 ? ["android.permission.READ_MEDIA_IMAGES"]
  : ["android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"];

const Screenshots = ({ screenshots }: { screenshots: State["screenshots"] }) => (
  <Automatic
    icon={Camera}
    title="Screenshots"
    detail={screenshots.on ? "Sent when you take one" : "Not sent"}
    label="Send screenshots"
    on={screenshots.on}
    onChange={(on) => Clip.setScreenshots(on)}
    why="Android needs you to allow all photos so MyClip can see new screenshots. It doesn't open your other photos."
    missing={[!screenshots.photos && { label: "Allow photos", onPress: () => allow(...photos) }]}
  />
);

function Pair({ state, onLink }: { state: State; onLink: (link: string) => void }) {
  const [typing, setTyping] = useState(false);
  const [link, setLink] = useState("");
  const scan = async () => {
    try {
      const found = await Clip.scan();
      if (found) onLink(found);
    } catch {
      setTyping(true);
      Alert.alert("Scanner unavailable", "Choose Copy Link on your Mac and paste the link here instead.");
    }
  };
  const { offer } = state;
  if (offer)
    return (
      <View style={[s.card, s.pad]} accessibilityLiveRegion="polite">
        <Text style={s.title}>Pair with {offer.name}?</Text>
        <Text style={s.dim}>What you copy will be sent to it. Only pair if your Mac shows this number:</Text>
        <Text style={s.number} accessibilityLabel={offer.number.split("").join(" ")}>{offer.number}</Text>
        <Button label="Pair" onPress={() => Clip.accept(offer.number)} />
      </View>
    );
  return (
    <View style={[s.card, s.pad]}>
      <Text style={s.title}>Pair with your Mac</Text>
      <Text style={s.dim}>
        {state.listening
          ? "Click MyClip in the Mac menu bar and choose Pair a Phone. Your Mac will appear here."
          : "Connect Tailscale on this phone and your Mac first."}
      </Text>
      <Button quiet label="Scan code instead" icon={<QrCode color={white} size={20} />} onPress={scan} />
      {typing ? (
        <>
          <TextInput
            style={s.field}
            value={link}
            onChangeText={setLink}
            placeholder="myclip://pair?…"
            placeholderTextColor="#857d6c"
            accessibilityLabel="Pairing link"
            autoCapitalize="none"
            autoCorrect={false}
          />
          <Button quiet label="Pair" onPress={() => onLink(link)} />
        </>
      ) : (
        <Pressable accessibilityRole="button" style={s.link} onPress={() => setTyping(true)}>
          <Text style={s.dim}>Paste a link instead</Text>
        </Pressable>
      )}
    </View>
  );
}

const time = (ms: number) => new Date(ms).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });

function Main() {
  const [state, setState] = useState<State>();
  const asking = useRef(false);

  // Any app or web page can open a pairing link, so always ask first.
  const confirm = async (link: string) => {
    if (asking.current) return;
    const host = await Clip.hostOf(link);
    if (!host) return Alert.alert("That isn't a MyClip code", "Choose Pair a Phone on your Mac and scan the code it shows.");
    asking.current = true;
    const done = () => (asking.current = false);
    Alert.alert(
      "Pair with this Mac?",
      `What you copy will be sent to ${host}. Only continue if you just chose Pair a Phone on your own Mac.`,
      [
        { text: "Cancel", style: "cancel", onPress: done },
        { text: "Pair", onPress: () => { done(); Clip.pair(link); } },
      ],
      { cancelable: true, onDismiss: done },
    );
  };

  useEffect(() => {
    Clip.state().then((json) => setState(JSON.parse(json)));
    const changes = Clip.addListener("change", (event) => setState(JSON.parse(event.state)));
    // Android only shows the clipboard to a window with focus, which arrives after the app is active.
    const focus = AppState.addEventListener("focus", () => Clip.read());
    const link = (url?: string | null) => { if (url?.startsWith("myclip://pair")) confirm(url); };
    Linking.getInitialURL().then(link);
    const links = Linking.addEventListener("url", (event) => link(event.url));
    return () => { changes.remove(); focus.remove(); links.remove(); };
  }, []);

  if (!state) return null;
  const status = {
    unpaired: "Not paired yet",
    tailscale: "Tailscale is off",
    connecting: "Looking for your Mac…",
    connected: "Connected over Tailscale",
  }[state.status];
  const unpair = () =>
    Alert.alert("Unpair this phone?", "It stops syncing until you scan a new code.", [
      { text: "Cancel", style: "cancel" },
      { text: "Unpair", style: "destructive", onPress: () => Clip.unpair() },
    ]);

  return (
    <ScrollView contentContainerStyle={s.body}>
      <View style={s.header}>
        <Image source={require("./mark.png")} style={s.mark} />
        <View style={s.grow}>
          <Text style={s.brand}>MyClip</Text>
          <Text style={s.dim} accessibilityLiveRegion="polite">{status}</Text>
        </View>
      </View>

      {state.status === "unpaired" ? (
        <Pair state={state} onLink={confirm} />
      ) : (
        <>
          {state.status === "tailscale" && (
            <Notice icon={<WifiOff color={amber} size={22} />} title="Connect Tailscale to sync">
              <Text style={s.dim}>MyClip only sends over Tailscale. It reconnects on its own.</Text>
            </Notice>
          )}
          {!state.service && (
            <Notice icon={<MousePointerClick color={amber} size={22} />} title="Sync what you copy in other apps">
              <Text style={s.dim}>
                Android hides the clipboard from background apps. Turn on MyClip under Accessibility so it can notice when
                you copy. Until then, copies are sent when you open MyClip.
              </Text>
              <Button label="Open Accessibility" onPress={() => Clip.openAccessibility()} />
            </Notice>
          )}
          {state.devices.length > 0 && (
            <View style={s.card}>
              {state.devices.map((device, i) => (
                <DeviceRow key={device.id} device={device} state={state} first={i === 0} />
              ))}
            </View>
          )}
          <Codes codes={state.codes} />
          <Screenshots screenshots={state.screenshots} />
          <View style={[s.card, s.row]}>
            {state.last?.from ? <ArrowDownToLine color={amber} size={22} /> : <ArrowUpFromLine color={amber} size={22} />}
            <View style={s.grow}>
              <Text style={s.title}>
                {!state.last ? "Copy something to sync it" : `${state.last.kind} from ${state.last.from ?? "this phone"}`}
              </Text>
              <Text style={s.dim}>{state.last ? time(state.last.time) : "Text and images, in both directions"}</Text>
            </View>
          </View>
          {state.status === "connecting" && <Button quiet label="Try again" onPress={() => Clip.retry()} />}
          <Pressable accessibilityRole="button" style={s.link} onPress={unpair}>
            <Text style={s.dim}>Unpair</Text>
          </Pressable>
        </>
      )}
    </ScrollView>
  );
}

export default function App() {
  const [ready] = useFonts({ Manrope_500Medium, Manrope_700Bold });
  return (
    <SafeAreaProvider>
      <SafeAreaView style={s.screen}>
        <StatusBar style="light" />
        {ready && <Main />}
      </SafeAreaView>
    </SafeAreaProvider>
  );
}
