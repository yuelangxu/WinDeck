#import "ViewController.h"
#import <UserNotifications/UserNotifications.h>

static NSString * const kGoalKey = @"hydrate_goal";
static NSString * const kTodayKey = @"hydrate_today";
static NSString * const kTodayDateKey = @"hydrate_today_date";
static NSString * const kGlassMlKey = @"hydrate_glass_ml";
static NSString * const kHistoryKey = @"hydrate_history"; // dict date->count

@interface ViewController ()
@property (nonatomic, strong) UILabel *progressLabel;
@property (nonatomic, strong) UILabel *detailLabel;
@property (nonatomic, strong) UIProgressView *progressView;
@property (nonatomic, strong) UILabel *streakLabel;
@property (nonatomic, strong) UILabel *historyLabel;
@property (nonatomic, strong) UIStepper *goalStepper;
@property (nonatomic, strong) UILabel *goalValueLabel;
@property (nonatomic, strong) UISegmentedControl *glassControl;
@property (nonatomic, assign) NSInteger goal;
@property (nonatomic, assign) NSInteger todayCount;
@property (nonatomic, assign) NSInteger glassMl;
@property (nonatomic, strong) NSMutableDictionary<NSString *, NSNumber *> *history;
@end

@implementation ViewController

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = [UIColor colorWithRed:0.95 green:0.98 blue:1.0 alpha:1.0];
    self.navigationItem.title = @"HydrateMate";
    self.navigationController.navigationBar.prefersLargeTitles = YES;
    self.navigationItem.rightBarButtonItem = [[UIBarButtonItem alloc] initWithBarButtonSystemItem:UIBarButtonSystemItemAction target:self action:@selector(shareSummary)];

    [self loadState];
    [self buildUI];
    [self refreshUI];
    [self scheduleReminders];
}

- (void)loadState {
    NSUserDefaults *d = [NSUserDefaults standardUserDefaults];
    NSInteger savedGoal = [d integerForKey:kGoalKey];
    self.goal = savedGoal > 0 ? savedGoal : 8;
    self.glassMl = [d integerForKey:kGlassMlKey] > 0 ? [d integerForKey:kGlassMlKey] : 250;
    NSDictionary *savedHistory = [d dictionaryForKey:kHistoryKey];
    self.history = savedHistory ? [savedHistory mutableCopy] : [NSMutableDictionary dictionary];

    NSString *savedDate = [d stringForKey:kTodayDateKey];
    NSString *today = [self todayString];
    if ([savedDate isEqualToString:today]) {
        self.todayCount = [d integerForKey:kTodayKey];
    } else {
        if (savedDate.length > 0) {
            self.history[savedDate] = @([d integerForKey:kTodayKey]);
        }
        self.todayCount = 0;
        [d setObject:today forKey:kTodayDateKey];
        [d setInteger:0 forKey:kTodayKey];
    }
    [self trimHistory];
}

- (void)trimHistory {
    // keep last 14 days
    NSArray *keys = [[self.history allKeys] sortedArrayUsingSelector:@selector(compare:)];
    if (keys.count > 14) {
        NSInteger removeCount = keys.count - 14;
        for (NSInteger i = 0; i < removeCount; i++) { [self.history removeObjectForKey:keys[i]]; }
    }
}

- (void)saveState {
    NSUserDefaults *d = [NSUserDefaults standardUserDefaults];
    [d setInteger:self.goal forKey:kGoalKey];
    [d setInteger:self.todayCount forKey:kTodayKey];
    [d setObject:[self todayString] forKey:kTodayDateKey];
    [d setInteger:self.glassMl forKey:kGlassMlKey];
    self.history[[self todayString]] = @(self.todayCount);
    [self trimHistory];
    [d setObject:self.history forKey:kHistoryKey];
    [d synchronize];
}

- (NSString *)todayString {
    NSDateFormatter *f = [[NSDateFormatter alloc] init];
    f.dateFormat = @"yyyy-MM-dd";
    return [f stringFromDate:[NSDate date]];
}

- (void)buildUI {
    UIScrollView *scroll = [[UIScrollView alloc] init];
    scroll.translatesAutoresizingMaskIntoConstraints = NO;
    [self.view addSubview:scroll];

    UIView *content = [[UIView alloc] init];
    content.translatesAutoresizingMaskIntoConstraints = NO;
    [scroll addSubview:content];

    [NSLayoutConstraint activateConstraints:@[
        [scroll.topAnchor constraintEqualToAnchor:self.view.safeAreaLayoutGuide.topAnchor],
        [scroll.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor],
        [scroll.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor],
        [scroll.bottomAnchor constraintEqualToAnchor:self.view.bottomAnchor],
        [content.topAnchor constraintEqualToAnchor:scroll.topAnchor],
        [content.leadingAnchor constraintEqualToAnchor:scroll.leadingAnchor],
        [content.trailingAnchor constraintEqualToAnchor:scroll.trailingAnchor],
        [content.bottomAnchor constraintEqualToAnchor:scroll.bottomAnchor],
        [content.widthAnchor constraintEqualToAnchor:scroll.widthAnchor]
    ]];

    UILabel *subtitle = [[UILabel alloc] init];
    subtitle.text = @"Small sips, steady energy. Track your water through the day.";
    subtitle.font = [UIFont systemFontOfSize:14];
    subtitle.textColor = [UIColor colorWithWhite:0.35 alpha:1.0];
    subtitle.numberOfLines = 0;

    UIView *card = [self cardView];
    self.progressLabel = [[UILabel alloc] init];
    self.progressLabel.font = [UIFont systemFontOfSize:40 weight:UIFontWeightHeavy];
    self.progressLabel.textColor = [UIColor colorWithRed:0.06 green:0.45 blue:0.85 alpha:1.0];

    self.detailLabel = [[UILabel alloc] init];
    self.detailLabel.font = [UIFont systemFontOfSize:15 weight:UIFontWeightMedium];
    self.detailLabel.textColor = [UIColor colorWithWhite:0.25 alpha:1.0];
    self.detailLabel.numberOfLines = 0;

    self.progressView = [[UIProgressView alloc] initWithProgressViewStyle:UIProgressViewStyleDefault];
    self.progressView.progressTintColor = [UIColor colorWithRed:0.06 green:0.45 blue:0.85 alpha:1.0];
    self.progressView.trackTintColor = [UIColor colorWithRed:0.86 green:0.92 blue:0.98 alpha:1.0];
    self.progressView.transform = CGAffineTransformMakeScale(1.0f, 2.0f);

    self.streakLabel = [[UILabel alloc] init];
    self.streakLabel.font = [UIFont systemFontOfSize:13];
    self.streakLabel.textColor = [UIColor colorWithWhite:0.4 alpha:1.0];
    self.streakLabel.numberOfLines = 0;

    UIStackView *cardStack = [[UIStackView alloc] initWithArrangedSubviews:@[self.progressLabel, self.detailLabel, self.progressView, self.streakLabel]];
    cardStack.axis = UILayoutConstraintAxisVertical;
    cardStack.spacing = 10;
    cardStack.translatesAutoresizingMaskIntoConstraints = NO;
    [card addSubview:cardStack];
    [NSLayoutConstraint activateConstraints:@[
        [cardStack.topAnchor constraintEqualToAnchor:card.topAnchor constant:18],
        [cardStack.leadingAnchor constraintEqualToAnchor:card.leadingAnchor constant:16],
        [cardStack.trailingAnchor constraintEqualToAnchor:card.trailingAnchor constant:-16],
        [cardStack.bottomAnchor constraintEqualToAnchor:card.bottomAnchor constant:-18]
    ]];

    UIButton *addBtn = [self primaryButton:@"＋  Log a glass" action:@selector(addGlass)];
    UIButton *undoBtn = [self secondaryButton:@"Undo" action:@selector(undoGlass)];
    UIStackView *btnRow = [[UIStackView alloc] initWithArrangedSubviews:@[addBtn, undoBtn]];
    btnRow.axis = UILayoutConstraintAxisHorizontal;
    btnRow.spacing = 12;
    btnRow.distribution = UIStackViewDistributionFillEqually;

    UIButton *quick1 = [self secondaryButton:@"+250 ml" action:@selector(addQuick250)];
    UIButton *quick2 = [self secondaryButton:@"+500 ml" action:@selector(addQuick500)];
    UIButton *resetBtn = [self secondaryButton:@"Reset today" action:@selector(resetToday)];
    [resetBtn setTitleColor:[UIColor colorWithRed:0.75 green:0.2 blue:0.2 alpha:1.0] forState:UIControlStateNormal];
    UIStackView *quickRow = [[UIStackView alloc] initWithArrangedSubviews:@[quick1, quick2, resetBtn]];
    quickRow.axis = UILayoutConstraintAxisHorizontal;
    quickRow.spacing = 8;
    quickRow.distribution = UIStackViewDistributionFillEqually;

    UIView *settings = [self cardView];
    UILabel *settingsTitle = [[UILabel alloc] init];
    settingsTitle.text = @"Settings";
    settingsTitle.font = [UIFont systemFontOfSize:18 weight:UIFontWeightBold];

    UILabel *goalLabel = [[UILabel alloc] init];
    goalLabel.text = @"Daily goal (glasses)";
    goalLabel.font = [UIFont systemFontOfSize:14];
    goalLabel.textColor = [UIColor colorWithWhite:0.35 alpha:1.0];

    self.goalValueLabel = [[UILabel alloc] init];
    self.goalValueLabel.font = [UIFont systemFontOfSize:18 weight:UIFontWeightBold];
    self.goalValueLabel.textAlignment = NSTextAlignmentRight;

    self.goalStepper = [[UIStepper alloc] init];
    self.goalStepper.minimumValue = 1;
    self.goalStepper.maximumValue = 20;
    self.goalStepper.value = self.goal;
    [self.goalStepper addTarget:self action:@selector(goalChanged:) forControlEvents:UIControlEventValueChanged];

    UIStackView *goalRow = [[UIStackView alloc] initWithArrangedSubviews:@[goalLabel, self.goalValueLabel, self.goalStepper]];
    goalRow.axis = UILayoutConstraintAxisHorizontal;
    goalRow.spacing = 10;
    goalRow.alignment = UIStackViewAlignmentCenter;

    UILabel *glassLabel = [[UILabel alloc] init];
    glassLabel.text = @"Glass size";
    glassLabel.font = [UIFont systemFontOfSize:14];
    glassLabel.textColor = [UIColor colorWithWhite:0.35 alpha:1.0];

    self.glassControl = [[UISegmentedControl alloc] initWithItems:@[@"200 ml", @"250 ml", @"300 ml"]];
    if (self.glassMl == 200) self.glassControl.selectedSegmentIndex = 0;
    else if (self.glassMl == 300) self.glassControl.selectedSegmentIndex = 2;
    else self.glassControl.selectedSegmentIndex = 1;
    [self.glassControl addTarget:self action:@selector(glassChanged:) forControlEvents:UIControlEventValueChanged];

    UIButton *remindBtn = [UIButton buttonWithType:UIButtonTypeSystem];
    [remindBtn setTitle:@"Enable 2-hour reminders (8am–8pm)" forState:UIControlStateNormal];
    remindBtn.titleLabel.font = [UIFont systemFontOfSize:14 weight:UIFontWeightSemibold];
    [remindBtn addTarget:self action:@selector(scheduleReminders) forControlEvents:UIControlEventTouchUpInside];

    UIStackView *settingsStack = [[UIStackView alloc] initWithArrangedSubviews:@[settingsTitle, goalRow, glassLabel, self.glassControl, remindBtn]];
    settingsStack.axis = UILayoutConstraintAxisVertical;
    settingsStack.spacing = 12;
    settingsStack.translatesAutoresizingMaskIntoConstraints = NO;
    [settings addSubview:settingsStack];
    [NSLayoutConstraint activateConstraints:@[
        [settingsStack.topAnchor constraintEqualToAnchor:settings.topAnchor constant:16],
        [settingsStack.leadingAnchor constraintEqualToAnchor:settings.leadingAnchor constant:16],
        [settingsStack.trailingAnchor constraintEqualToAnchor:settings.trailingAnchor constant:-16],
        [settingsStack.bottomAnchor constraintEqualToAnchor:settings.bottomAnchor constant:-16]
    ]];

    UIView *historyCard = [self cardView];
    UILabel *hTitle = [[UILabel alloc] init];
    hTitle.text = @"Last 7 days";
    hTitle.font = [UIFont systemFontOfSize:18 weight:UIFontWeightBold];
    self.historyLabel = [[UILabel alloc] init];
    self.historyLabel.font = [UIFont monospacedDigitSystemFontOfSize:13 weight:UIFontWeightRegular];
    self.historyLabel.textColor = [UIColor colorWithWhite:0.25 alpha:1.0];
    self.historyLabel.numberOfLines = 0;
    UIStackView *hStack = [[UIStackView alloc] initWithArrangedSubviews:@[hTitle, self.historyLabel]];
    hStack.axis = UILayoutConstraintAxisVertical;
    hStack.spacing = 10;
    hStack.translatesAutoresizingMaskIntoConstraints = NO;
    [historyCard addSubview:hStack];
    [NSLayoutConstraint activateConstraints:@[
        [hStack.topAnchor constraintEqualToAnchor:historyCard.topAnchor constant:16],
        [hStack.leadingAnchor constraintEqualToAnchor:historyCard.leadingAnchor constant:16],
        [hStack.trailingAnchor constraintEqualToAnchor:historyCard.trailingAnchor constant:-16],
        [hStack.bottomAnchor constraintEqualToAnchor:historyCard.bottomAnchor constant:-16]
    ]];

    UILabel *tip = [[UILabel alloc] init];
    tip.text = @"Tip: keep a bottle nearby. HydrateMate is a habit helper, not medical advice. Data stays on device.";
    tip.font = [UIFont systemFontOfSize:12];
    tip.textColor = [UIColor colorWithWhite:0.45 alpha:1.0];
    tip.numberOfLines = 0;
    tip.textAlignment = NSTextAlignmentCenter;

    UIStackView *main = [[UIStackView alloc] initWithArrangedSubviews:@[subtitle, card, btnRow, quickRow, settings, historyCard, tip]];
    main.axis = UILayoutConstraintAxisVertical;
    main.spacing = 16;
    main.translatesAutoresizingMaskIntoConstraints = NO;
    [content addSubview:main];
    [NSLayoutConstraint activateConstraints:@[
        [main.topAnchor constraintEqualToAnchor:content.topAnchor constant:16],
        [main.leadingAnchor constraintEqualToAnchor:content.leadingAnchor constant:16],
        [main.trailingAnchor constraintEqualToAnchor:content.trailingAnchor constant:-16],
        [main.bottomAnchor constraintEqualToAnchor:content.bottomAnchor constant:-24]
    ]];
}

- (UIButton *)primaryButton:(NSString *)title action:(SEL)action {
    UIButton *b = [UIButton buttonWithType:UIButtonTypeSystem];
    [b setTitle:title forState:UIControlStateNormal];
    b.titleLabel.font = [UIFont systemFontOfSize:17 weight:UIFontWeightBold];
    b.backgroundColor = [UIColor colorWithRed:0.06 green:0.45 blue:0.85 alpha:1.0];
    [b setTitleColor:[UIColor whiteColor] forState:UIControlStateNormal];
    b.layer.cornerRadius = 14;
    b.contentEdgeInsets = UIEdgeInsetsMake(14, 12, 14, 12);
    [b addTarget:self action:action forControlEvents:UIControlEventTouchUpInside];
    return b;
}
- (UIButton *)secondaryButton:(NSString *)title action:(SEL)action {
    UIButton *b = [UIButton buttonWithType:UIButtonTypeSystem];
    [b setTitle:title forState:UIControlStateNormal];
    b.titleLabel.font = [UIFont systemFontOfSize:15 weight:UIFontWeightSemibold];
    b.backgroundColor = [UIColor colorWithRed:0.90 green:0.94 blue:0.99 alpha:1.0];
    [b setTitleColor:[UIColor colorWithRed:0.06 green:0.45 blue:0.85 alpha:1.0] forState:UIControlStateNormal];
    b.layer.cornerRadius = 14;
    b.contentEdgeInsets = UIEdgeInsetsMake(12, 10, 12, 10);
    [b addTarget:self action:action forControlEvents:UIControlEventTouchUpInside];
    return b;
}

- (UIView *)cardView {
    UIView *v = [[UIView alloc] init];
    v.backgroundColor = [UIColor whiteColor];
    v.layer.cornerRadius = 18;
    v.layer.shadowColor = [UIColor blackColor].CGColor;
    v.layer.shadowOpacity = 0.06;
    v.layer.shadowRadius = 8;
    v.layer.shadowOffset = CGSizeMake(0, 2);
    return v;
}

- (void)refreshUI {
    self.goalValueLabel.text = [NSString stringWithFormat:@"%ld", (long)self.goal];
    self.progressLabel.text = [NSString stringWithFormat:@"%ld / %ld", (long)self.todayCount, (long)self.goal];
    NSInteger ml = self.todayCount * self.glassMl;
    NSInteger goalMl = self.goal * self.glassMl;
    float pct = self.goal > 0 ? (float)self.todayCount / (float)self.goal : 0;
    if (pct > 1) pct = 1;
    self.progressView.progress = pct;
    self.detailLabel.text = [NSString stringWithFormat:@"%ld ml today • goal %ld ml (%d%%)", (long)ml, (long)goalMl, (int)(pct * 100)];
    if (self.todayCount >= self.goal) {
        self.streakLabel.text = @"Goal reached for today. Nice work.";
    } else {
        NSInteger left = self.goal - self.todayCount;
        self.streakLabel.text = [NSString stringWithFormat:@"%ld glass%@ to go. Next sip counts.", (long)left, left == 1 ? @"" : @"es"];
    }

    // history
    NSMutableArray *lines = [NSMutableArray array];
    NSArray *keys = [[self.history allKeys] sortedArrayUsingSelector:@selector(compare:)];
    NSArray *last = keys.count > 7 ? [keys subarrayWithRange:NSMakeRange(keys.count - 7, 7)] : keys;
    for (NSString *k in [[last reverseObjectEnumerator] allObjects]) {
        NSInteger c = [self.history[k] integerValue];
        NSString *mark = c >= self.goal ? @"✅" : @"•";
        [lines addObject:[NSString stringWithFormat:@"%@  %@  %ld glass(es) (%ld ml)", mark, k, (long)c, (long)(c * self.glassMl)]];
    }
    self.historyLabel.text = lines.count ? [lines componentsJoinedByString:@"\n"] : @"No history yet. Log your first glass today.";
}

- (void)addGlass { [self addGlasses:1]; }
- (void)addQuick250 { [self addMl:250]; }
- (void)addQuick500 { [self addMl:500]; }
- (void)addMl:(NSInteger)ml {
    NSInteger glasses = (NSInteger)ceil((double)ml / (double)MAX(self.glassMl,1));
    [self addGlasses:glasses];
}
- (void)addGlasses:(NSInteger)n {
    self.todayCount += n;
    [self saveState];
    [self refreshUI];
    UIImpactFeedbackGenerator *h = [[UIImpactFeedbackGenerator alloc] initWithStyle:UIImpactFeedbackStyleLight];
    [h impactOccurred];
}

- (void)undoGlass {
    if (self.todayCount > 0) self.todayCount -= 1;
    [self saveState];
    [self refreshUI];
}

- (void)resetToday {
    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"Reset today" message:@"Set today's count back to 0?" preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
    [a addAction:[UIAlertAction actionWithTitle:@"Reset" style:UIAlertActionStyleDestructive handler:^(__kindof UIAlertAction * _Nonnull action) {
        self.todayCount = 0;
        [self saveState];
        [self refreshUI];
    }]];
    [self presentViewController:a animated:YES completion:nil];
}

- (void)goalChanged:(UIStepper *)s {
    self.goal = (NSInteger)s.value;
    [self saveState];
    [self refreshUI];
}

- (void)glassChanged:(UISegmentedControl *)c {
    if (c.selectedSegmentIndex == 0) self.glassMl = 200;
    else if (c.selectedSegmentIndex == 2) self.glassMl = 300;
    else self.glassMl = 250;
    [self saveState];
    [self refreshUI];
}

- (void)shareSummary {
    NSString *text = [NSString stringWithFormat:@"HydrateMate summary (%@): %ld/%ld glasses (%ld ml). Goal: %ld ml. #HydrateMate",
                      [self todayString], (long)self.todayCount, (long)self.goal, (long)(self.todayCount*self.glassMl), (long)(self.goal*self.glassMl)];
    UIActivityViewController *av = [[UIActivityViewController alloc] initWithActivityItems:@[text] applicationActivities:nil];
    [self presentViewController:av animated:YES completion:nil];
}

- (void)scheduleReminders {
    UNUserNotificationCenter *center = [UNUserNotificationCenter currentNotificationCenter];
    [center removeAllPendingNotificationRequests];

    NSArray *hours = @[@8,@10,@12,@14,@16,@18,@20];
    for (NSNumber *h in hours) {
        UNMutableNotificationContent *content = [[UNMutableNotificationContent alloc] init];
        content.title = @"HydrateMate";
        content.body = @"Time for a glass of water. Small sips add up.";
        content.sound = [UNNotificationSound defaultSound];

        NSDateComponents *comp = [[NSDateComponents alloc] init];
        comp.hour = [h integerValue];
        comp.minute = 0;
        UNCalendarNotificationTrigger *trigger = [UNCalendarNotificationTrigger triggerWithDateMatchingComponents:comp repeats:YES];
        NSString *ident = [NSString stringWithFormat:@"hydrate.%@", h];
        UNNotificationRequest *req = [UNNotificationRequest requestWithIdentifier:ident content:content trigger:trigger];
        [center addNotificationRequest:req withCompletionHandler:nil];
    }

    UIAlertController *a = [UIAlertController alertControllerWithTitle:@"Reminders scheduled"
                                                                message:@"HydrateMate will nudge you every 2 hours from 8:00 to 20:00 (if notifications are allowed)."
                                                         preferredStyle:UIAlertControllerStyleAlert];
    [a addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
    [self presentViewController:a animated:YES completion:nil];
}

@end
