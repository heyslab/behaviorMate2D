"""Simulate allo-ego or pretraining using the saved locations and sensor pins.

Generates bc_testing_settings.json for BehaviorMate, without changing bc_settings.json.
Run fake_arduino.py, select the generated settings in BehaviorMate, and start the
experiment. Stop the simulation with Ctrl-C.
"""
import argparse
import json
from pathlib import Path
import re
from time import monotonic, sleep

from UdpComm import UdpComm


def load_profile(path, name):
    # Settings permit // comments and trailing commas; preserve quoted strings.
    text = Path(path).read_text()
    text = re.sub(r'"(?:\\.|[^"\\])*"|//[^\n]*',
                  lambda match: '' if match.group().startswith('//') else match.group(), text)
    text = re.sub(r'("(?:\\.|[^"\\])*")|,\s*(?=[}\]])',
                  lambda match: match.group(1) or '', text)
    return json.loads(text)[name]


def port_center(port):
    x, y = port['locations'][0]
    width, height = port['size']
    return (x + width / 2, y + height / 2)


def write_test_settings(source, profile_name):
    profile = load_profile(source, profile_name)
    # BehaviorMate listens on 5000; fake_arduino.py listens on 4096 and replies to 5000.
    profile['controllers']['behavior_controller'].update(
        ip='127.0.0.1', send_port=4096, receive_port=5000)
    profile['controllers']['position_controller'].update(
        ip='127.0.0.1', send_port=5005, receive_port=5005)
    destination = source.resolve().with_name('bc_testing_settings.json')
    if destination == source.resolve():
        raise ValueError('--settings must point to the source settings, not bc_testing_settings.json')
    settings = {profile_name: profile, '_system': load_profile(source, '_system')}
    text = json.dumps(settings, indent=4)
    text = re.sub(r'\[(?:[\s\d.,\[\]-])*\]',
                  lambda match: json.dumps(json.loads(match.group())), text)
    destination.write_text(text + '\n')
    return profile, destination


def send_position(comm, position):
    comm.sendMessage(json.dumps({'position': {'xy': position}}))


def move(comm, start, end, duration=0.5, frequency=30):
    steps = max(1, round(duration * frequency))
    for step in range(1, steps + 1):
        fraction = step / steps
        point = tuple(a + (b - a) * fraction for a, b in zip(start, end))
        send_position(comm, point)
        sleep(duration / steps)


def lick_at_port(position_comm, behavior_comm, port, duration):
    # Send arrival BEFORE licking, and allow BehaviorMate to process the position.
    send_position(position_comm, port_center(port))
    sleep(0.5)
    pin = port['sensor']
    deadline = monotonic() + duration
    try:
        while monotonic() < deadline:
            send_position(position_comm, port_center(port))
            behavior_comm.sendMessage(json.dumps({'lick': {'action': 'start', 'pin': pin}}))
            sleep(0.01)
            behavior_comm.sendMessage(json.dumps({'lick': {'action': 'stop', 'pin': pin}}))
            sleep(0.13)
    finally:
        behavior_comm.sendMessage(json.dumps({'lick': {'action': 'stop', 'pin': pin}}))


def visit_sequence(case, profile="allo-ego-pretraining"):
    exclusive = profile == "allo-ego"
    if case == 'normal':
        return [
            ('Patch 1: outer choice locks inner; outer revisit is locked' if exclusive else
             'Patch 1: both ports available initially; harvested-port revisit is locked',
             [('patch_1_outer', True), ('patch_1_inner', True), ('patch_1_outer', True)]),
            ('Patch 2: outer choice locks inner; outer revisit is locked' if exclusive else
             'Patch 2: both ports available initially; harvested-port revisit is locked',
             [('patch_2_outer', True), ('patch_2_inner', True), ('patch_2_outer', True)]),
        ]
    # Each group is one patch visit, with a hallway exit at its end.
    # These labels describe expected availability, not measured reward confirmations.
    return [
        ('1. Choose patch-1 outer: inner and outer revisit must give NO rewards' if exclusive else
         '1. Harvest both patch-1 ports; revisit outer must give NO rewards',
         [('patch_1_outer', True), ('patch_1_inner', True), ('patch_1_outer', True)]),
        ('2. Return to patch 1 after exit: BOTH ports must give NO rewards',
         [('patch_1_outer', True), ('patch_1_inner', True)]),
        ('3. Enter patch 2 WITHOUT licking: patch 1 must remain locked',
         [('patch_2_inner', False)]),
        ('4. Return to patch 1: BOTH ports must still give NO rewards',
         [('patch_1_outer', True), ('patch_1_inner', True)]),
        ('5. Lick patch-2 inner: this must unlock BOTH patch-1 ports',
         [('patch_2_inner', True)]),
        ('6. Return to patch 1: outer should reward and lock inner' if exclusive else
         '6. Return to patch 1: BOTH ports should reward again',
         [('patch_1_outer', True), ('patch_1_inner', True)]),
        ('7. Lick patch-2 outer to prepare the next cycle',
         [('patch_2_outer', True)]),
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--settings', type=Path,
                        default=Path(__file__).resolve().parents[1] / 'bc_settings.json')
    parser.add_argument('--lick-seconds', type=float, default=3)
    parser.add_argument('--profile', choices=('allo-ego', 'allo-ego-pretraining'),
                        default='allo-ego-pretraining')
    parser.add_argument('--case', choices=('normal', 'patch-lockout'), default='patch-lockout',
                        help='patch-lockout checks port lockout before/after an opposite-patch lick')
    parser.add_argument('--cycles', type=int, default=0, help='number of cycles; 0 repeats until Ctrl-C')
    parser.add_argument('--prepare-only', action='store_true',
                        help='generate localhost settings and exit without sending messages')
    args = parser.parse_args()
    if args.cycles < 0:
        parser.error('--cycles must be nonnegative')
    if args.lick_seconds <= 0:
        parser.error('--lick-seconds must be positive')
    profile, test_settings = write_test_settings(args.settings, args.profile)
    print('In BehaviorMate select {} / {}. Run fake_arduino.py in another terminal.'.format(
        test_settings, args.profile), flush=True)
    if args.prepare_only:
        return
    contexts = {context['id']: context for context in profile['contexts']}
    groups = visit_sequence(args.case, args.profile)
    controller = profile['controllers']['behavior_controller']
    # Target BehaviorMate's receive ports, not its command destinations.
    position_comm = UdpComm('127.0.0.1', profile['controllers']['position_controller']['receive_port'])
    behavior_comm = UdpComm('127.0.0.1', controller['receive_port'])
    width, height = profile['environment_size']
    hallway_x = width * 0.75
    # Approximate the pictured doorways at the bottom and top of the left patches.
    doors = {'patch_1': (width * 0.27, height * 0.90),
             'patch_2': (width * 0.27, height * 0.15)}
    current = (hallway_x, height * 0.75)
    send_position(position_comm, current)
    print('Simulating {}. Start the experiment in BehaviorMate.'.format(args.profile), flush=True)
    try:
        cycle = 0
        while args.cycles == 0 or cycle < args.cycles:
            cycle += 1
            for label, group in groups:
                print(label, flush=True)
                door = doors[group[0][0][:7]]
                for target in ((hallway_x, door[1]), door):
                    move(position_comm, current, target)
                    current = target
                for name, do_lick in group:
                    port = contexts[name]
                    center = port_center(port)
                    approach = (center[0], door[1])
                    for target in (approach, center):
                        move(position_comm, current, target)
                        current = target
                    print('Visiting {} at {}, sensor {}'.format(
                        port['id'], center, port['sensor']), flush=True)
                    if do_lick:
                        lick_at_port(position_comm, behavior_comm, port, args.lick_seconds)
                    else:
                        send_position(position_comm, center)
                        sleep(args.lick_seconds)
                    for target in (approach, door):
                        move(position_comm, current, target)
                        current = target
                target = (hallway_x, door[1])
                move(position_comm, current, target)
                current = target
                sleep(0.5)
    except KeyboardInterrupt:
        print('Stopped.')


if __name__ == '__main__':
    main()
