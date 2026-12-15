import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../video_proof/capture_recovery.dart';
import '../home/home_screen.dart';
import '../challenges/challenges_screen.dart';
import '../profile/profile_screen.dart';

class AppShellScreen extends ConsumerStatefulWidget {
  const AppShellScreen({super.key});

  @override
  ConsumerState<AppShellScreen> createState() => _AppShellScreenState();
}

class _AppShellScreenState extends ConsumerState<AppShellScreen>
    with WidgetsBindingObserver {
  int _selectedIndex = 0;
  late final CaptureRecovery _recovery;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _recovery = ref.read(captureRecoveryProvider);
    _recovery.attach(
      ref.read(authRepositoryProvider),
      ref.read(identityApiClientProvider),
      (message, onVisible) {
        if (mounted) {
          ScaffoldMessenger.of(context)
              .showSnackBar(SnackBar(content: Text(message), onVisible: onVisible));
        }
      },
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _recovery.foreground();
    } else if (state == AppLifecycleState.hidden ||
        state == AppLifecycleState.paused) {
      _recovery.background();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _recovery.detach();
    super.dispose();
  }

  void _selectTab(int index) {
    if (_selectedIndex == index) return;
    ScaffoldMessenger.of(context).removeCurrentSnackBar();
    setState(() => _selectedIndex = index);
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    body: switch (_selectedIndex) {
      1 => const ChallengesScreen(),
      2 => const ProfileScreen(),
      _ => HomeScreen(onFindChallenge: () => _selectTab(1)),
    },
    bottomNavigationBar: NavigationBar(
      selectedIndex: _selectedIndex,
      onDestinationSelected: _selectTab,
      destinations: const [
        NavigationDestination(
          icon: Icon(Icons.home_outlined),
          selectedIcon: Icon(Icons.home),
          label: 'Home',
        ),
        NavigationDestination(
          icon: Icon(Icons.emoji_events_outlined),
          label: 'Challenges',
          selectedIcon: Icon(Icons.emoji_events),
        ),
        NavigationDestination(
          icon: Icon(Icons.person_outline),
          selectedIcon: Icon(Icons.person),
          label: 'Profile',
        ),
      ],
    ),
  );
}
