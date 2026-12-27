package com.tomato.live.tracking;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.Rider;
import org.springframework.stereotype.Component;

/**
 * Computes great-circle distance using the Haversine formula and estimates ETA
 * from the rider's actual GPS coordinates and configured average delivery speed.
 * Never fabricates coordinates or ETAs when data is unavailable.
 */
@Component
public class EtaCalculator {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    private final double avgSpeedMetersPerSecond;

    public EtaCalculator(TomatoProperties properties) {
        double kmph = Math.max(5.0, properties.getRider().getDefaultAvgSpeedKmph());
        this.avgSpeedMetersPerSecond = (kmph * 1000.0) / 3600.0;
    }

    public double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dPhi = Math.toRadians(lat2 - lat1);
        double dLambda = Math.toRadians(lng2 - lng1);

        double sinHalfPhi = Math.sin(dPhi / 2.0);
        double sinHalfLambda = Math.sin(dLambda / 2.0);
        double a = sinHalfPhi * sinHalfPhi
                + Math.cos(phi1) * Math.cos(phi2) * sinHalfLambda * sinHalfLambda;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return Math.round(EARTH_RADIUS_METERS * c * 100.0) / 100.0;
    }

    public EtaEstimate estimate(Order order, Rider rider) {
        OrderStatus status = order.getStatus();
        if (status == OrderStatus.DELIVERED) {
            return new EtaEstimate(0.0, 0);
        }
        if (status == OrderStatus.CANCELLED) {
            return new EtaEstimate(null, null);
        }
        if (rider == null || rider.getCurrentLat() == null || rider.getCurrentLng() == null) {
            return new EtaEstimate(null, null);
        }

        double totalDistanceMeters;
        if (status == OrderStatus.PICKED_UP) {
            totalDistanceMeters = distanceMeters(
                    rider.getCurrentLat(), rider.getCurrentLng(),
                    order.getDeliveryLat(), order.getDeliveryLng()
            );
        } else {
            // Rider must still travel to the restaurant before delivering to the customer.
            double toRestaurant = distanceMeters(
                    rider.getCurrentLat(), rider.getCurrentLng(),
                    order.getRestaurant().getLat(), order.getRestaurant().getLng()
            );
            double toCustomer = distanceMeters(
                    order.getRestaurant().getLat(), order.getRestaurant().getLng(),
                    order.getDeliveryLat(), order.getDeliveryLng()
            );
            totalDistanceMeters = Math.round((toRestaurant + toCustomer) * 100.0) / 100.0;
        }

        int etaSeconds = (int) Math.max(30, Math.ceil(totalDistanceMeters / avgSpeedMetersPerSecond));
        return new EtaEstimate(totalDistanceMeters, etaSeconds);
    }

    public record EtaEstimate(Double distanceMeters, Integer etaSeconds) {
    }
}
