import 'package:flutter_test/flutter_test.dart';

import 'acceptance/registration_roster.dart';

void main() {
  test(
    'P09 requires both distinct owners even if the supplied rows all match',
    () {
      final accounts = {'boris': 'one', 'anna': 'two'};
      final bindings = {'one': {}, 'two': {}};
      Set<String> read() => registrationOwners('P09', {
        'accounts': accounts,
        'bindings': bindings,
      });

      expect(read(), {'one', 'two'});
      bindings.remove('two');
      expect(read, throwsFormatException);
      accounts.remove('anna');
      expect(read, throwsFormatException);
      accounts['anna'] = 'two';
      bindings['other'] = {};
      expect(read, throwsFormatException);
      accounts['anna'] = 'one';
      expect(read, throwsFormatException);
    },
  );
}
