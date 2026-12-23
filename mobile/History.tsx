import React, { useEffect, useState } from "react";
import { Alert, BackHandler, FlatList, Image, Platform, Pressable, StyleSheet, Text, ToastAndroid, View } from "react-native";
import { ArrowLeft, EllipsisVertical, Image as Picture } from "lucide-react-native";
import Clip, { type Entry, type State } from "./modules/clip";
import { amber, dim, s, Toggle, white } from "./ui";

const h = StyleSheet.create({
  icon: { width: 48, height: 48, alignItems: "center", justifyContent: "center" },
  thumb: { width: 56, height: 56, borderRadius: 12, backgroundColor: "#332e23", alignItems: "center", justifyContent: "center", overflow: "hidden" },
  item: { flexDirection: "row", alignItems: "center", gap: 14, paddingLeft: 18, paddingRight: 6, paddingVertical: 12, minHeight: 72, borderRadius: 20, backgroundColor: "#201d16" },
  empty: { textAlign: "center", padding: 32 },
});

const when = (ms: number) => {
  const date = new Date(ms), time = date.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
  const midnight = new Date().setHours(0, 0, 0, 0);
  if (ms >= midnight) return time;
  // Rounded, because a day with a clock change isn't 24 hours.
  const days = Math.round((midnight - new Date(ms).setHours(0, 0, 0, 0)) / 86_400_000);
  return `${days === 1 ? "Yesterday" : date.toLocaleDateString([], { weekday: "long" })}, ${time}`;
};

function Thumbnail({ id }: { id: string }) {
  const [uri, setUri] = useState<string | null>(null);
  useEffect(() => {
    let shown = true;
    Clip.small(id).then((found) => shown && setUri(found));
    return () => { shown = false; };
  }, [id]);
  return (
    <View style={h.thumb}>
      {uri ? <Image source={{ uri }} style={{ width: 56, height: 56 }} /> : <Picture color={dim} size={22} />}
    </View>
  );
}

const copy = async (id: string) => {
  const copied = await Clip.again(id);
  // Android 13 and newer show their own message for a copy.
  if (!copied) ToastAndroid.show("That item is gone", ToastAndroid.SHORT);
  else if (Number(Platform.Version) < 33) ToastAndroid.show("Copied", ToastAndroid.SHORT);
};

function Item({ entry }: { entry: Entry }) {
  const image = entry.kind !== "Text";
  const title = image ? entry.kind : entry.preview;
  const detail = `${entry.from ?? "This phone"} · ${when(entry.time)}`;
  const more = () =>
    Alert.alert("Delete this from your history?", image ? detail : title.slice(0, 120), [
      { text: "Cancel", style: "cancel" },
      { text: "Delete", style: "destructive", onPress: () => Clip.forget(entry.id) },
    ], { cancelable: true });
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${title}, ${detail}`}
      accessibilityHint="Copies it again"
      onPress={() => copy(entry.id)}
      style={({ pressed }) => [h.item, pressed && { opacity: 0.7 }]}
    >
      {image && <Thumbnail id={entry.id} />}
      <View style={s.grow}>
        <Text style={s.text} numberOfLines={3}>{title}</Text>
        <Text style={s.dim} numberOfLines={1}>{detail}</Text>
      </View>
      <Pressable accessibilityRole="button" accessibilityLabel="Delete" onPress={more} style={h.icon}>
        <EllipsisVertical color={dim} size={20} />
      </Pressable>
    </Pressable>
  );
}

export default function History({ history, onClose }: { history: State["history"]; onClose: () => void }) {
  const [entries, setEntries] = useState<Entry[]>();
  useEffect(() => {
    Clip.history().then((json) => setEntries(JSON.parse(json)));
  }, [history.version]);
  useEffect(() => {
    const back = BackHandler.addEventListener("hardwareBackPress", () => { onClose(); return true; });
    return () => back.remove();
  }, [onClose]);

  const clear = () =>
    Alert.alert("Clear your history?", "This deletes every saved item on this phone. Your clipboard stays as it is.", [
      { text: "Cancel", style: "cancel" },
      { text: "Clear", style: "destructive", onPress: () => Clip.clearHistory() },
    ]);
  const toggle = (on: boolean) => {
    if (on || !history.count) return Clip.setHistory(on);
    Alert.alert("Turn off history?", "This also deletes every saved item on this phone.", [
      { text: "Cancel", style: "cancel" },
      { text: "Turn off", style: "destructive", onPress: () => Clip.setHistory(false) },
    ]);
  };

  return (
    <FlatList
      data={entries ?? []}
      keyExtractor={(entry) => entry.id}
      renderItem={({ item }) => <Item entry={item} />}
      contentContainerStyle={[s.body, { gap: 8 }]}
      ListHeaderComponent={
        <View style={{ gap: 14, marginBottom: 6 }}>
          <View style={[s.header, { gap: 4 }]}>
            <Pressable accessibilityRole="button" accessibilityLabel="Back" onPress={onClose} style={[h.icon, { marginLeft: -12 }]}>
              <ArrowLeft color={white} size={24} />
            </Pressable>
            <Text style={[s.brand, s.grow]}>History</Text>
            {history.count > 0 && (
              <Pressable accessibilityRole="button" onPress={clear} style={s.link}>
                <Text style={[s.title, { color: amber }]}>Clear</Text>
              </Pressable>
            )}
          </View>
          <View style={[s.card, s.row]}>
            <View style={s.grow}>
              <Text style={s.title}>Save history</Text>
              <Text style={s.dim}>Kept on this phone for up to 7 days. One-time codes aren't saved.</Text>
            </View>
            <Toggle label="Save history" on={history.on} onChange={toggle} />
          </View>
        </View>
      }
      ListEmptyComponent={
        entries && (
          <Text style={[s.dim, h.empty]}>
            {history.on ? "What you sync from now on will show up here." : "History is off."}
          </Text>
        )
      }
    />
  );
}
