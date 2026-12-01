package com.example.moviereservation.service;

import com.example.moviereservation.dto.request.ReservationRequestDto;
import com.example.moviereservation.dto.response.ReservationResponseDto;
import com.example.moviereservation.entity.*;
import com.example.moviereservation.enums.ReservationStatus;
import com.example.moviereservation.exceptions.InvalidEntityException;
import com.example.moviereservation.exceptions.ResourceNotFoundException;
import com.example.moviereservation.mapper.ReservationMapper;
import com.example.moviereservation.repository.ReservationRepository;
import com.example.moviereservation.repository.ReservationSeatRepository;
import com.example.moviereservation.repository.ScheduleRepository;
import com.example.moviereservation.repository.UserRepository;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
@AllArgsConstructor
@Slf4j
public class ReservationServiceImpl implements ReservationService {

    private final ReservationMapper mapper;
    private final ReservationRepository repository;
    private final ReservationSeatRepository reservationSeatRepository;
    private final UserRepository userRepository;
    private final ScheduleRepository scheduleRepository;
    private final ScheduleSeatService scheduleSeatService;
    private final PricingService pricingService;

    private void validateScheduleSeats(List<ScheduleSeat> seats,Integer scheduleId){
        seats.forEach(
            seat -> {
                if (!seat.getAvailable())
                    throw new IllegalArgumentException("Schedule Seat with id: " + seat.getId() + " is already Reserved");
                if (!seat.getSchedule().getId().equals(scheduleId))
                    throw new InvalidEntityException("Schedule Seat with id: " + seat.getId() + " doesn't belong to schedule: " + scheduleId);

            }
            );
    }

    @Transactional
    @Override
    public ReservationResponseDto reserveSchedule(ReservationRequestDto request) {
        Schedule schedule = scheduleRepository.findById(request.getScheduleId()).orElseThrow(
                () -> new ResourceNotFoundException("Schedule with Id: " + request.getScheduleId() + "Not Found")
        );
        User user = userRepository.findById(request.getUserId()).orElseThrow(
                () -> new ResourceNotFoundException("User with Id: " + request.getUserId() + "Not Found")
        );
        List<ScheduleSeat> scheduleSeats = scheduleSeatService.getAllByIdsForUpdate(
                request.getScheduleSeatIds().stream()
                        .distinct()
                        .toList());

        if(request.getScheduleSeatIds().size() != scheduleSeats.size())
            throw new ResourceNotFoundException("Schedule Seats not Found");
        validateScheduleSeats(scheduleSeats,schedule.getId());

        float totalPrice = (float) pricingService.calculatePrice(scheduleSeats,schedule);

        Reservation reservation = mapper.toEntity(request);
        reservation.setSchedule(schedule);
        reservation.setUser(user);
        reservation.setTotalPrice(totalPrice);
        reservation.setBookingDate(LocalDate.now());

        List<ReservationSeat> reservationSeats = new ArrayList<>();
        Reservation saved = repository.save(reservation);
        for(ScheduleSeat seat : scheduleSeats){
            seat.setAvailable(false);
            reservationSeats.add(new ReservationSeat(null, saved, seat));
        }
        reservationSeatRepository.saveAll(reservationSeats);
        scheduleSeatService.saveAll(scheduleSeats);

        ReservationResponseDto dto = mapper.toDto(saved);

        dto.setReservedSeatsIds(reservationSeatRepository.getReservedSeatsIds(dto.getId()));
        return dto;
    }

    @Transactional
    @Override
    public void cancelReservation(Integer reservationId) {
        Reservation reservation = repository.findById(reservationId).orElseThrow(
                () -> new ResourceNotFoundException("Reservation with id: " + reservationId + " Not Found")
        );
        if (reservation.getStatus().equals(ReservationStatus.CANCELLED))
            throw new InvalidEntityException("Reservation Already cancelled");

        reservation.setStatus(ReservationStatus.CANCELLED);
        List<ScheduleSeat> reservedSeats = reservationSeatRepository.getReservedSeats(reservationId);
        for (ScheduleSeat seat : reservedSeats){
            seat.setAvailable(true);
        }
        scheduleSeatService.saveAll(reservedSeats);
        reservationSeatRepository.deleteAllByReservationId(reservationId);
    }

    @Transactional
    @Override
    public void approveReservation(Integer reservationId) {
        Reservation reservation = repository.findById(reservationId).orElseThrow(
                () -> new ResourceNotFoundException("Reservation with id: " + reservationId + " Not Found")
        );
        if (!ReservationStatus.PENDING.equals(reservation.getStatus()))
            throw new InvalidEntityException("Only PENDING reservations can be approved");

        reservation.setStatus(ReservationStatus.CONFIRMED);
    }

    @Override
    public List<ReservationResponseDto> getByUserId(Integer userId) {
        userRepository.findById(userId).orElseThrow(
                () -> new ResourceNotFoundException("User with id: "+ userId + " Not Found")
        );
        List<Reservation> reservations = repository.findAllByUserId(userId);
        return reservations.stream()
                .map(mapper::toDto)
                .toList();
    }

    @Override
    @Scheduled(cron = "${reservation.expiry.cron}")
    @Transactional
    public void ExpireOldReservations() {
        int updated = repository.expireOldReservations(LocalDateTime.now());
        log.info("Updated Reservations: {} Expired", updated);
    }

}
