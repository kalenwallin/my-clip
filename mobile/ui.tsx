import React from "react";
import { StyleSheet, Switch } from "react-native";

export const amber = "#ffb83d",
  ink = "#14120d",
  dim = "#b3ab9a",
  white = "#fbf7ee";

export const s = StyleSheet.create({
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

export function Toggle(props: { label: string; on: boolean; disabled?: boolean; onChange: (on: boolean) => void }) {
  return (
    <Switch
      accessibilityLabel={props.label}
      value={props.on}
      disabled={props.disabled}
      onValueChange={props.onChange}
      trackColor={{ true: amber, false: "#4a4436" }}
      thumbColor={white}
      style={props.disabled && { opacity: 0.45 }}
    />
  );
}
