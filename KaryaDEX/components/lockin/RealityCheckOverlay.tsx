import React, { useState, useEffect } from 'react';
import { View, Text, StyleSheet, Modal, TouchableOpacity, Switch, TextInput, Platform, KeyboardAvoidingView, ScrollView } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Ionicons } from '@expo/vector-icons';
import { useTheme } from '@/constants/ThemeContext';
import { brand } from '@/constants/theme';
import { lockinStorage } from '../../services/lockin/lockinStorage';
import { LockinModule } from '@/modules/expo-module-lockin/src';

interface RealityCheckOverlayProps {
  visible: boolean;
  userId: string;
  onClose: () => void;
}

export function RealityCheckOverlay({ visible, userId, onClose }: RealityCheckOverlayProps) {
  const { colors } = useTheme();
  const insets = useSafeAreaInsets();
  const [isEnabled, setIsEnabled] = useState(true);
  const [delaySeconds, setDelaySeconds] = useState('10');
  const [promptQuestion, setPromptQuestion] = useState('Why are you opening this app?');

  useEffect(() => {
    if (!visible) return;
    lockinStorage.getRealityCheck(userId).then((cfg) => {
      if (cfg) {
        setIsEnabled(cfg.isEnabled);
        setDelaySeconds(String(cfg.delaySeconds || 10));
        setPromptQuestion(cfg.promptQuestion || 'Why are you opening this app?');
      }
    }).catch(() => {});
  }, [visible, userId]);

  const handleSave = async () => {
    const parsedDelay = parseInt(delaySeconds, 10) || 10;
    await lockinStorage.upsertRealityCheck({
      userId,
      delaySeconds: parsedDelay,
      promptQuestion,
      isEnabled,
    });
    try {
      await LockinModule.updateRealityCheck(isEnabled, parsedDelay, promptQuestion);
    } catch {
      // Safe fallback when native module unavailable
    }
    onClose();
  };

  return (
    <Modal visible={visible} animationType="slide" transparent onRequestClose={onClose}>
      <KeyboardAvoidingView
        style={styles.overlay}
        behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
      >
        <View
          style={[
            styles.container,
            {
              backgroundColor: colors.surface,
              paddingBottom: Platform.OS === 'web' ? 24 : Math.max(insets.bottom, 20),
            },
          ]}
        >
          <ScrollView showsVerticalScrollIndicator={false} keyboardShouldPersistTaps="handled">
          <View style={styles.header}>
            <Text style={[styles.title, { color: colors.text }]}>Reality Check Pause</Text>
            <TouchableOpacity onPress={onClose}>
              <Ionicons name="close" size={24} color={colors.textSecondary} />
            </TouchableOpacity>
          </View>

          <Text style={[styles.description, { color: colors.textSecondary }]}>
            Adds intentional friction before opening distracting apps by showing a breathing pause countdown and intent question.
          </Text>

          <View style={styles.row}>
            <Text style={[styles.label, { color: colors.text }]}>Enable Reality Check</Text>
            <Switch value={isEnabled} onValueChange={setIsEnabled} trackColor={{ true: brand.violet }} />
          </View>

          <View style={styles.field}>
            <Text style={[styles.label, { color: colors.text }]}>Pause Countdown (seconds)</Text>
            <TextInput
              style={[styles.input, { backgroundColor: colors.surfaceSecondary, color: colors.text }]}
              value={delaySeconds}
              onChangeText={setDelaySeconds}
              keyboardType="number-pad"
              maxLength={2}
            />
          </View>

          <View style={styles.field}>
            <Text style={[styles.label, { color: colors.text }]}>Intent Prompt Question</Text>
            <TextInput
              style={[styles.input, { backgroundColor: colors.surfaceSecondary, color: colors.text }]}
              value={promptQuestion}
              onChangeText={setPromptQuestion}
              placeholder="e.g. Why are you opening this app?"
            />
          </View>

          <TouchableOpacity style={[styles.saveButton, { backgroundColor: brand.violet }]} onPress={handleSave}>
            <Text style={styles.saveText}>Save Settings</Text>
          </TouchableOpacity>
          </ScrollView>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

const styles = StyleSheet.create({
  overlay: { flex: 1, backgroundColor: 'rgba(0,0,0,0.5)', justifyContent: 'center', alignItems: 'center' },
  container: { width: '90%', borderRadius: 20, padding: 24 },
  header: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 16 },
  title: { fontSize: 20, fontWeight: '700' },
  description: { fontSize: 14, marginBottom: 20, lineHeight: 20 },
  row: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: 16 },
  field: { marginBottom: 16 },
  label: { fontSize: 15, fontWeight: '600', marginBottom: 8 },
  input: { borderRadius: 12, padding: 12, fontSize: 16 },
  saveButton: { borderRadius: 12, padding: 16, alignItems: 'center', marginTop: 12 },
  saveText: { color: '#FFF', fontSize: 16, fontWeight: '600' },
});